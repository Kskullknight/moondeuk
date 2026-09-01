package kr.moondeuk.api.review.workbench.application;

import kr.moondeuk.api.review.generation.application.dto.LlmCallRecord;
import kr.moondeuk.api.review.generation.domain.TokenEstimator;
import kr.moondeuk.api.review.generation.infrastructure.ai.BedrockConcurrencyLimiter;
import kr.moondeuk.api.review.generation.infrastructure.ai.LlmClient;
import kr.moondeuk.api.review.generation.infrastructure.ai.StackedSummaryPromptProvider;
import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.chunk.Chunk;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.task.TaskExecutor;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.stream.Collectors;

// 세그먼트별 독립 요약 — 전역 문항 배분의 입력(세그먼트 설명)을 만든다. 롤링(Refine)이 아니라 세그먼트끼리 독립이라 병렬.
// 요약은 배분 입력일 뿐 생성 입력이 아니므로 손실이 문항 품질로 전이되지 않는다. structural·semantic이 같은 요약기를 써서
// 두 파이프라인의 차이가 오직 경계 판정뿐이 되게 한다.
@Slf4j
@Component
public class SegmentSummarizer {

    private final LlmClient llmClient;
    private final StackedSummaryPromptProvider promptProvider;
    private final TaskExecutor executor;
    private final BedrockConcurrencyLimiter limiter;
    private final int maxInputTokens;
    private final double summaryTargetRatio;

    public SegmentSummarizer(@Qualifier("sdkBedrockLlmClient") LlmClient llmClient,
                             StackedSummaryPromptProvider promptProvider,
                             @Qualifier("virtualTaskExecutor") TaskExecutor executor,
                             BedrockConcurrencyLimiter limiter,
                             @Value("${stacked.max-input-tokens:100000}") int maxInputTokens,
                             @Value("${stacked.summary.target-ratio:0.4}") double summaryTargetRatio) {
        this.llmClient = llmClient;
        this.promptProvider = promptProvider;
        this.executor = executor;
        this.limiter = limiter;
        this.maxInputTokens = maxInputTokens;
        this.summaryTargetRatio = summaryTargetRatio;
    }

    // segments는 [start, end) 0-base 청크 범위. 반환 순서 = segments 순서.
    public SummaryBatch summarizeAll(List<Chunk> chunks, List<int[]> segments, String modelId) {
        List<String> texts = segments.stream()
                .map(segment -> chunks.subList(segment[0], segment[1]).stream()
                        .map(Chunk::getText)
                        .collect(Collectors.joining("\n\n")))
                .toList();
        // 호출 전에 전부 검사 — 하나라도 마진을 넘으면 비용을 쓰지 않고 중단 (Refine soloSummarize와 동일 정책)
        for (int i = 0; i < texts.size(); i++) {
            if (TokenEstimator.estimateTokens(texts.get(i)) > maxInputTokens) {
                throw new IllegalStateException("세그먼트 " + (i + 1) + " 요약 입력이 토큰 마진 초과: " + maxInputTokens);
            }
        }
        List<CompletableFuture<Summary>> futures = new ArrayList<>();
        for (int i = 0; i < texts.size(); i++) {
            int segment = i + 1;
            String text = texts.get(i);
            futures.add(CompletableFuture.supplyAsync(() -> limiter.run(() -> summarize(segment, text, modelId)),
                    executor));
        }
        List<Summary> summaries;
        try {
            summaries = futures.stream().map(CompletableFuture::join).toList();
        } catch (CompletionException e) {
            if (e.getCause() instanceof RuntimeException cause) {
                throw cause;
            }
            throw e;
        }
        return new SummaryBatch(summaries.stream().map(Summary::text).toList(),
                summaries.stream().map(Summary::call).toList());
    }

    private Summary summarize(int segment, String text, String modelId) {
        int target = (int) (text.length() * summaryTargetRatio);
        String userPrompt = promptProvider.firstUserPrompt(text, target);
        int outputCap = TokenEstimator.summaryOutputCap(target);
        long start = System.nanoTime();
        String summary = llmClient.summarize(modelId, promptProvider.systemPrompt(), userPrompt, outputCap);
        long durationMs = (System.nanoTime() - start) / 1_000_000;
        log.info("세그먼트 요약 완료 [seg={}, model={}, inTok≈{}, outTok≈{}, {}ms]", segment, modelId,
                TokenEstimator.estimateTokens(userPrompt), TokenEstimator.estimateTokens(summary), durationMs);
        return new Summary(summary, new LlmCallRecord("summary", segment, modelId,
                TokenEstimator.estimateTokens(userPrompt), TokenEstimator.estimateTokens(summary), durationMs));
    }

    private record Summary(String text, LlmCallRecord call) {
    }

    public record SummaryBatch(List<String> summaries, List<LlmCallRecord> calls) {
    }
}
