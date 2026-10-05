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
import kr.moondeuk.api.review.generation.application.cluster.ClusterGeneration.ClusterQuizzes.EmptyReason;
import kr.moondeuk.api.review.generation.application.dto.LlmCallRecord;
import kr.moondeuk.api.review.generation.domain.TokenEstimator;
import kr.moondeuk.api.review.generation.exception.ConceptExtractionEmptyException;
import kr.moondeuk.api.review.generation.exception.EmptyQuizSourceException;
import kr.moondeuk.api.review.generation.exception.NotQuizzableSourceException;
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
// 클러스터마다 원문(문서 순서 연결)으로 배분된 수만큼 문항 생성(학습 목표 주입). 워크벤치 ClusterPipeline 과
// 운영 ClusterFileQuizGenerator 가 같이 쓴다 (DEV-422).
// 문항 수는 청크 수에 묶이지 않는다 — k 는 청크를 묶은 단위라 청크 수를 넘을 수 없지만, 목표 문항 수 min(개념 수, 예산)은
// 클러스터 원문 길이에 비례해 나눠 준다(클러스터당 최소 quizzesPerCluster). 예전엔 문항 수 = k × quizzesPerCluster 라
// 청크가 적은 문서(5쪽 창 PDF 16쪽 → 4청크 → 3문항, 헤더 적은 md)가 개념 수와 무관하게 몇 문항으로 끝났다(2026-09-18).
// 개념 수가 없는 방식(dendrogram·leiden)은 k 자체가 주제 수 신호라 목표를 k × quizzesPerCluster 로 둔다.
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

    public ClusterQuizGenerator(LlmClient llmClient,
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
            extraction = conceptExtractor.extract(chunks, options.conceptModelId());
            if (extraction.concepts().isEmpty()) {
                // 판독 불가·무의미 자료 — CONCEPT_EXTRACTION_EMPTY(재시도 무의미)로 분류돼야 하므로 IllegalState(UNKNOWN)가 아니다
                // (DEV-568, DEV-598)
                log.warn("개념 추출 결과가 비어 있어 생성 실패 처리 [learningGoal 길이={}]",
                        extraction.learningGoal() == null ? 0 : extraction.learningGoal().length());
                throw new ConceptExtractionEmptyException();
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
        int target = extraction != null
                ? Math.min(extraction.concepts().size(), options.totalBudget())
                : plan.size() * perCluster;
        int[] planned = allocate(target, perCluster, plan.clusters().stream()
                .map(members -> members.stream().mapToInt(i -> chunks.get(i).getText().length()).sum())
                .toList());
        log.info("클러스터 문항 배분 [target={}, planned={}]", target, java.util.Arrays.toString(planned));
        List<CompletableFuture<ClusterQuizzes>> futures = new ArrayList<>();
        for (int i = 0; i < plan.size(); i++) {
            int index = i + 1;
            int count = planned[i];
            List<Integer> members = plan.clusters().get(i);
            String instruction = promptProvider.generationInstruction(
                    options.injectLearningGoal() ? learningGoal : null, count);
            futures.add(CompletableFuture.supplyAsync(
                    () -> limiter.run(() -> generateOne(index, members, chunks, instruction, count,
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

    // 클러스터마다 minEach 를 보장하고, 남는 몫(total − 보장 합)을 가중치 비례로 나눈다. 끝수는 나머지가 큰 순(동률은 앞 클러스터).
    // total 이 보장 합보다 작으면 보장만 — 클러스터를 비우지 않는다. 가중치가 전부 0이면 균등.
    public static int[] allocate(int total, int minEach, List<Integer> weights) {
        int n = weights.size();
        int[] result = new int[n];
        java.util.Arrays.fill(result, minEach);
        int rest = total - minEach * n;
        if (n == 0 || rest <= 0) {
            return result;
        }
        long weightSum = weights.stream().mapToLong(Integer::longValue).sum();
        double[] remainders = new double[n];
        int given = 0;
        for (int i = 0; i < n; i++) {
            double share = weightSum == 0 ? rest / (double) n : rest * (double) weights.get(i) / weightSum;
            int whole = (int) Math.floor(share);
            result[i] += whole;
            remainders[i] = share - whole;
            given += whole;
        }
        List<Integer> order = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            order.add(i);
        }
        order.sort((a, b) -> Double.compare(remainders[b], remainders[a]));
        for (int i = 0; i < rest - given; i++) {
            result[order.get(i % n)]++;
        }
        return result;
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
        EmptyReason emptyReason = EmptyReason.NONE;
        try {
            quizzes = llmClient.generateQuizCommandsFromMarkdown(generationModelId, markdown, instruction);
        } catch (NotQuizzableSourceException | NoValidQuizException | EmptyQuizSourceException e) {
            // 클러스터 하나가 유효 문항 0개(구조 불량·거절 선언 모두)여도 파일 전체를 실패시키지 않는다 — 빈 클러스터로
            // 남겨 상위(emptyClusterIndexes·meta.emptyClusters)가 보고하고, 전부 비었을 때만 파일을 실패시킨다 (DEV-422)
            // 빈 이유를 남겨 전부 거절이면 상위가 NOT_QUIZZABLE_SOURCE 로 분류한다 — 빈 마크다운은 구조 불량과 같이 본다 (DEV-598)
            log.warn("클러스터 유효 문항 없음 [cluster={}, 사유={}]", index, e.getClass().getSimpleName());
            quizzes = List.of();
            emptyReason = e instanceof NotQuizzableSourceException ? EmptyReason.REFUSED : EmptyReason.INVALID;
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
                        outputTokens, durationMs), count, emptyReason);
    }

    public record KChoice(int value, String source) {
    }
}
