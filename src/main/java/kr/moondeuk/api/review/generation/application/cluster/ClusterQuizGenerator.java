package kr.moondeuk.api.review.generation.application.cluster;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.function.Supplier;
import java.util.stream.Collectors;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.task.TaskExecutor;
import org.springframework.stereotype.Component;

import kr.moondeuk.api.review.generation.application.cluster.ClusterGeneration.ClusterQuizzes;
import kr.moondeuk.api.review.generation.application.dto.LlmCallRecord;
import kr.moondeuk.api.review.generation.domain.TokenEstimator;
import kr.moondeuk.api.review.generation.domain.cluster.AgglomerativeClusterer;
import kr.moondeuk.api.review.generation.domain.cluster.ClusterPlan;
import kr.moondeuk.api.review.generation.domain.cluster.LeidenClusterer;
import kr.moondeuk.api.review.generation.infrastructure.ai.BedrockConcurrencyLimiter;
import kr.moondeuk.api.review.generation.infrastructure.ai.ClusterPromptProvider;
import kr.moondeuk.api.review.generation.infrastructure.ai.LlmClient;
import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.chunk.Chunk;
import kr.moondeuk.api.review.quiz.domain.QuizCommand;
import kr.moondeuk.api.review.quiz.exception.NoValidQuizException;
import lombok.extern.slf4j.Slf4j;

// DEV-417 채택 레시피의 실행기 — 개념 추출(LLM 1회) → k = min(개념 수, 예산, 청크 수−1) → 응집형 클러스터링(LLM 0회) →
// 클러스터마다 원문(문서 순서 연결)으로 정확히 quizzesPerCluster 문항 생성(학습 목표 주입). 워크벤치 ClusterPipeline 과
// 운영 ClusterFileQuizGenerator 가 같이 쓴다 (DEV-422).
// k 하한: 클러스터 원문 합이 한 호출의 토큰 마진(maxInputTokens)을 넘지 않도록 ceil(총 추정 토큰 / 마진) 이상으로 올린다 —
// 대용량 문서에서 k=1 클러스터가 컨텍스트를 넘겨 실패하는 것을 막는다(상한 cap 안에서).
@Slf4j
@Component
public class ClusterQuizGenerator {

    private final LlmClient llmClient;
    private final ConceptExtractor conceptExtractor;
    private final ClusterPromptProvider promptProvider;
    private final TaskExecutor executor;
    private final BedrockConcurrencyLimiter limiter;
    private final int maxInputTokens;

    public ClusterQuizGenerator(@Qualifier("sdkBedrockLlmClient") LlmClient llmClient,
                                ConceptExtractor conceptExtractor,
                                ClusterPromptProvider promptProvider,
                                @Qualifier("virtualTaskExecutor") TaskExecutor executor,
                                BedrockConcurrencyLimiter limiter,
                                @Value("${stacked.max-input-tokens:100000}") int maxInputTokens) {
        this.llmClient = llmClient;
        this.conceptExtractor = conceptExtractor;
        this.promptProvider = promptProvider;
        this.executor = executor;
        this.limiter = limiter;
        this.maxInputTokens = maxInputTokens;
    }

    public ClusterGeneration generate(List<Chunk> chunks, Supplier<List<float[]>> embeddings, ClusterOptions options) {
        int perCluster = options.quizzesPerCluster();
        String kMethod = options.kMethod();
        ConceptExtractor.Extraction extraction = null;
        List<LlmCallRecord> contextCalls = new ArrayList<>();
        String learningGoal;
        if (kMethod.equals("concepts")) {
            extraction = conceptExtractor.extract(chunks, options.generationModelId());
            if (extraction.concepts().isEmpty()) {
                throw new IllegalStateException("개념 추출 결과가 비어 있어 클러스터 수를 정할 수 없음");
            }
            learningGoal = extraction.learningGoal();
            contextCalls.add(extraction.call());
        } else {
            ConceptExtractor.LearningGoal goal = conceptExtractor.learningGoalFromSummaries(chunks,
                    options.summaryModelId());
            learningGoal = goal.text();
            contextCalls.addAll(goal.calls());
        }
        List<float[]> vectors = embeddings.get();
        int cap = Math.max(1, Math.min(options.totalBudget() / perCluster, chunks.size() - 1));
        double[] mergeDistances = AgglomerativeClusterer.mergeDistances(vectors);
        int dendrogramK = AgglomerativeClusterer.suggestK(mergeDistances, 2, cap);
        Map<String, Object> methodMeta = new LinkedHashMap<>();
        KChoice k;
        ClusterPlan plan;
        if (kMethod.equals("leiden")) {
            int neighbors = Math.max(1, options.leidenNeighbors());
            ClusterPlan communities = LeidenClusterer.cluster(vectors, neighbors, options.leidenResolution());
            methodMeta.put("leidenNeighbors", neighbors);
            methodMeta.put("leidenResolution", options.leidenResolution());
            methodMeta.put("communities", communities.size());
            if (communities.size() > cap) {
                plan = AgglomerativeClusterer.mergeClusters(vectors, communities.clusters(), cap);
                methodMeta.put("mergedToCap", true);
                k = new KChoice(plan.size(), "budget");
            } else {
                plan = communities;
                methodMeta.put("mergedToCap", false);
                k = new KChoice(plan.size(), "leiden");
            }
        } else {
            k = kMethod.equals("dendrogram")
                    ? new KChoice(dendrogramK, "dendrogram")
                    : chooseK(extraction.concepts().size(), options.totalBudget() / perCluster, chunks.size());
            k = raiseToTokenFloor(k, chunks, cap);
            plan = AgglomerativeClusterer.cluster(vectors, k.value());
        }
        log.info("클러스터 계획 [method={}, concepts={}, budget={}, perCluster={}, chunks={}, k={}({}), "
                        + "clusters={}, dendrogramK={}]",
                kMethod, extraction == null ? "-" : extraction.concepts().size(), options.totalBudget(), perCluster,
                chunks.size(), k.value(), k.source(), plan.size(), dendrogramK);
        String instruction = promptProvider.generationInstruction(options.injectLearningGoal() ? learningGoal : null,
                perCluster);
        List<CompletableFuture<ClusterQuizzes>> futures = new ArrayList<>();
        for (int i = 0; i < plan.size(); i++) {
            int index = i + 1;
            List<Integer> members = plan.clusters().get(i);
            futures.add(CompletableFuture.supplyAsync(
                    () -> limiter.run(() -> generateOne(index, members, chunks, instruction, perCluster,
                            options.generationModelId())),
                    executor));
        }
        List<ClusterQuizzes> generated;
        try {
            generated = futures.stream().map(CompletableFuture::join).toList();
        } catch (CompletionException e) {
            if (e.getCause() instanceof RuntimeException cause) {
                throw cause;
            }
            throw e;
        }
        return new ClusterGeneration(generated, learningGoal, extraction != null ? "extract" : "summaries",
                extraction != null ? extraction.concepts() : List.of(), kMethod, k.value(), k.source(), dendrogramK,
                mergeDistances, methodMeta, contextCalls, perCluster, options.injectLearningGoal());
    }

    // k = min(개념 수, 예산, 청크 수−1), 최소 1. 동률은 concepts > budget > chunks 순으로 출처를 밝힌다 (관측용)
    public static KChoice chooseK(int conceptCount, int budget, int chunkCount) {
        KChoice choice = new KChoice(conceptCount, "concepts");
        if (budget < choice.value()) {
            choice = new KChoice(budget, "budget");
        }
        if (chunkCount - 1 < choice.value()) {
            choice = new KChoice(chunkCount - 1, "chunks");
        }
        return choice.value() < 1 ? new KChoice(1, choice.source()) : choice;
    }

    // 총 추정 토큰 / 마진 만큼은 나눠야 한 클러스터가 마진 안에 든다 — cap 을 넘지 않는 범위에서 올린다
    private KChoice raiseToTokenFloor(KChoice k, List<Chunk> chunks, int cap) {
        int totalTokens = chunks.stream().mapToInt(chunk -> TokenEstimator.estimateTokens(chunk.getText())).sum();
        int floor = Math.min(cap, (int) Math.ceil(totalTokens / (double) maxInputTokens));
        if (floor > k.value()) {
            log.info("클러스터 수 하한 적용 [k={}→{}, 총 토큰≈{}, 마진={}]", k.value(), floor, totalTokens, maxInputTokens);
            return new KChoice(floor, "tokens");
        }
        return k;
    }

    // 클러스터 원문(멤버 청크를 인덱스 순으로 연결)으로 count 문항 생성 — 배분 계약을 코드가 강제
    private ClusterQuizzes generateOne(int index, List<Integer> members, List<Chunk> chunks, String instruction,
                                       int count, String generationModelId) {
        String markdown = members.stream().map(i -> chunks.get(i).getText()).collect(Collectors.joining("\n\n"));
        long start = System.nanoTime();
        List<QuizCommand> quizzes;
        try {
            quizzes = generationModelId == null
                    ? llmClient.generateQuizCommandsFromMarkdown(markdown, instruction)
                    : llmClient.generateQuizCommandsFromMarkdown(generationModelId, markdown, instruction);
        } catch (NoValidQuizException e) {
            // 클러스터 하나가 유효 문항 0개여도 파일 전체를 실패시키지 않는다 — 빈 클러스터로 남겨
            // 상위(emptyClusterIndexes·meta.emptyClusters)가 보고하고, 전부 비었을 때만 파일을 실패시킨다 (DEV-422)
            log.warn("클러스터 유효 문항 없음 [cluster={}]", index);
            quizzes = List.of();
        }
        long durationMs = (System.nanoTime() - start) / 1_000_000;
        if (quizzes.size() > count) {
            log.warn("클러스터 문항 계약 초과 생성 절단 [cluster={}, 계약={}, 생성={}]", index, count, quizzes.size());
            quizzes = quizzes.subList(0, count);
        }
        int outputTokens = quizzes.stream()
                .mapToInt(q -> TokenEstimator.estimateTokens(q.question() + q.answer() + String.join("", q.choices())))
                .sum();
        return new ClusterQuizzes(index, members, List.copyOf(quizzes),
                new LlmCallRecord("generate", index, generationModelId,
                        TokenEstimator.estimateTokens(markdown) + TokenEstimator.estimateTokens(instruction),
                        outputTokens, durationMs));
    }

    public record KChoice(int value, String source) {
    }
}
