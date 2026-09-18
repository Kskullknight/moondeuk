package kr.moondeuk.api.review.generation.application.cluster;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.stream.Collectors;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.task.TaskExecutor;
import org.springframework.stereotype.Component;

import kr.moondeuk.api.review.generation.application.dto.ConceptExtraction;
import kr.moondeuk.api.review.generation.application.dto.LlmCallRecord;
import kr.moondeuk.api.review.generation.domain.TokenEstimator;
import kr.moondeuk.api.review.generation.infrastructure.ai.BedrockConcurrencyLimiter;
import kr.moondeuk.api.review.generation.infrastructure.ai.ClusterPromptProvider;
import kr.moondeuk.api.review.generation.infrastructure.ai.LlmClient;
import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.chunk.Chunk;
import lombok.extern.slf4j.Slf4j;

// 클러스터 파이프라인의 전역 맥락 공급자 (DEV-417).
// extract: 문서 전문 1회 호출로 학습 목표 요약 + 핵심 개념 목록(개념 수 = k 후보). 실험(#10156)에서 Sonnet 추출 개념 수는
//   사람 확정 대비 ±1~2. 입력이 토큰 마진을 넘으면 호출 전에 실패한다 — 문서 크기 제한이 있는 유일한 지점.
// learningGoalFromSummaries: k를 데이터(급증점·Leiden)로 정할 때 개념 목록이 필요 없으므로, 청크를 토큰 마진 안의 그룹으로
//   묶어 요약 모델로 병렬 요약하고(여럿이면 한 번 더 합쳐) 학습 목표만 만든다. 문서 크기 제한이 없다.
@Slf4j
@Component
public class ConceptExtractor {

    // 학습 목표 요약 출력 상한(토큰) — 500자 지시에 여유
    private static final int GOAL_OUTPUT_CAP = 1024;
    // 부분 요약을 이어붙인 길이가 이보다 길면 한 번 더 요약해 하나로 만든다
    private static final int MERGE_THRESHOLD_CHARS = 1500;

    private final LlmClient llmClient;
    private final ClusterPromptProvider promptProvider;
    private final TaskExecutor executor;
    private final BedrockConcurrencyLimiter limiter;
    private final int maxInputTokens;

    public ConceptExtractor(@Qualifier("sdkBedrockLlmClient") LlmClient llmClient,
                            ClusterPromptProvider promptProvider,
                            @Qualifier("virtualTaskExecutor") TaskExecutor executor,
                            BedrockConcurrencyLimiter limiter,
                            @Value("${app.review.generation.cluster.extract-max-input-tokens}") int maxInputTokens) {
        this.llmClient = llmClient;
        this.promptProvider = promptProvider;
        this.executor = executor;
        this.limiter = limiter;
        this.maxInputTokens = maxInputTokens;
    }

    // 문서 전문 추출이 토큰 마진 안에 드는지 — 운영 경로는 쓰지 않는다: 추출 상한을 요청 게이트(LLM_MAX_INPUT_TOKENS)와 같게 둬
    // 게이트를 통과한 문서는 여기서 넘치지 않는다(2026-09-18). 상한을 게이트보다 낮추면 이걸로 dendrogram 대체 경로를 연결해야 한다
    public boolean fitsExtraction(List<Chunk> chunks) {
        String document = chunks.stream().map(Chunk::getText).collect(Collectors.joining("\n\n"));
        return TokenEstimator.estimateTokens(promptProvider.extractUserPrompt(document)) <= maxInputTokens;
    }

    // generationModelId가 null이면 프로덕션 기본 모델(LlmClient가 처리)
    public Extraction extract(List<Chunk> chunks, String generationModelId) {
        String document = chunks.stream().map(Chunk::getText).collect(Collectors.joining("\n\n"));
        String userPrompt = promptProvider.extractUserPrompt(document);
        int inputTokens = TokenEstimator.estimateTokens(userPrompt);
        if (inputTokens > maxInputTokens) {
            throw new IllegalStateException("개념 추출 입력이 토큰 마진 초과: " + inputTokens + " > " + maxInputTokens);
        }
        long start = System.nanoTime();
        ConceptExtraction result = llmClient.extractConcepts(generationModelId, promptProvider.extractSystemPrompt(),
                userPrompt);
        long durationMs = (System.nanoTime() - start) / 1_000_000;
        List<String> concepts = result.concepts().stream()
                .filter(concept -> concept != null && !concept.isBlank())
                .map(String::strip)
                .toList();
        int outputTokens = TokenEstimator.estimateTokens(result.learningGoal() + String.join("", concepts));
        log.info("개념 추출 완료 [model={}, concepts={}, inTok≈{}, outTok≈{}, {}ms]", generationModelId,
                concepts.size(), inputTokens, outputTokens, durationMs);
        return new Extraction(result.learningGoal(), concepts,
                new LlmCallRecord("extract", null, generationModelId, inputTokens, outputTokens, durationMs));
    }

    // 청크를 앞에서부터 토큰 마진 안의 그룹으로 묶어 병렬 요약 → 그룹이 여럿이면 이어붙여(길면 한 번 더 요약) 학습 목표 하나로
    public LearningGoal learningGoalFromSummaries(List<Chunk> chunks, String summaryModelId) {
        List<String> groups = groupByTokenBudget(chunks);
        List<CompletableFuture<Summary>> futures = new ArrayList<>();
        for (int i = 0; i < groups.size(); i++) {
            int group = i + 1;
            String text = groups.get(i);
            futures.add(CompletableFuture.supplyAsync(() -> limiter.run(() -> summarize(group, text, summaryModelId)),
                    executor));
        }
        List<Summary> partials;
        try {
            partials = futures.stream().map(CompletableFuture::join).toList();
        } catch (CompletionException e) {
            if (e.getCause() instanceof RuntimeException cause) {
                throw cause;
            }
            throw e;
        }
        List<LlmCallRecord> calls = new ArrayList<>(partials.stream().map(Summary::call).toList());
        String joined = partials.stream().map(Summary::text).collect(Collectors.joining("\n\n"));
        if (partials.size() > 1 && joined.length() > MERGE_THRESHOLD_CHARS) {
            String toMerge = joined;
            // 병합 요약도 Bedrock 호출이므로 같은 동시성 제한을 지난다 — 부분 요약과 합쳐 한도를 넘지 않게
            Summary merged = limiter.run(() -> summarize(0, toMerge, summaryModelId));
            calls.add(merged.call());
            joined = merged.text();
        }
        log.info("학습 목표 요약 완료 [model={}, groups={}, calls={}, chars={}]", summaryModelId, groups.size(),
                calls.size(), joined.length());
        return new LearningGoal(joined, calls);
    }

    // 프롬프트 포함 추정 토큰이 마진을 넘지 않게 청크를 앞에서부터 묶는다. 청크 하나가 마진을 넘으면 홀로 그룹(요약기가 절단 없이 시도)
    private List<String> groupByTokenBudget(List<Chunk> chunks) {
        int overhead = TokenEstimator.estimateTokens(promptProvider.goalUserPrompt(""));
        int budget = Math.max(1, maxInputTokens - overhead);
        List<String> groups = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        int currentTokens = 0;
        for (Chunk chunk : chunks) {
            int tokens = TokenEstimator.estimateTokens(chunk.getText());
            if (current.length() > 0 && currentTokens + tokens > budget) {
                groups.add(current.toString());
                current.setLength(0);
                currentTokens = 0;
            }
            if (current.length() > 0) {
                current.append("\n\n");
            }
            current.append(chunk.getText());
            currentTokens += tokens;
        }
        if (current.length() > 0) {
            groups.add(current.toString());
        }
        return groups;
    }

    // group 0 = 병합 요약(부분 요약들을 입력으로)
    private Summary summarize(int group, String text, String summaryModelId) {
        String userPrompt = promptProvider.goalUserPrompt(text);
        long start = System.nanoTime();
        String summary = llmClient.summarize(summaryModelId, promptProvider.goalSystemPrompt(), userPrompt,
                GOAL_OUTPUT_CAP);
        long durationMs = (System.nanoTime() - start) / 1_000_000;
        return new Summary(summary == null ? "" : summary.strip(), new LlmCallRecord("summary",
                group == 0 ? null : group, summaryModelId, TokenEstimator.estimateTokens(userPrompt),
                TokenEstimator.estimateTokens(summary == null ? "" : summary), durationMs));
    }

    public record Extraction(String learningGoal, List<String> concepts, LlmCallRecord call) {
    }

    public record LearningGoal(String text, List<LlmCallRecord> calls) {
    }

    private record Summary(String text, LlmCallRecord call) {
    }
}
