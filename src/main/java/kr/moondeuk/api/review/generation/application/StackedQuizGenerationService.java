package kr.moondeuk.api.review.generation.application;

import kr.moondeuk.api.review.generation.application.dto.StackedGenerationResult;
import kr.moondeuk.api.review.generation.application.dto.StackedGenerationResult.SummaryStep;
import kr.moondeuk.api.review.generation.infrastructure.ai.LlmClient;
import kr.moondeuk.api.review.generation.infrastructure.ai.StackedSummaryPromptProvider;
import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.chunk.Chunk;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;

// DEV-415 적층(롤링 요약) 생성 실험 — 프로덕션 v4 경로와 완전 분리, 아무것도 저장하지 않는다.
// 청크 분할·소유권 검증은 SplitPreviewService를 재사용한다 (DEV-414 결과물).
@Slf4j
@Service
public class StackedQuizGenerationService {

    private static final int ASCII_CHARS_PER_TOKEN = 4;
    private static final int NON_ASCII_CHARS_PER_TOKEN = 2;

    private final SplitPreviewService splitPreviewService;
    private final LlmClient llmClient;
    private final StackedSummaryPromptProvider promptProvider;
    private final int maxInputTokens;

    public StackedQuizGenerationService(SplitPreviewService splitPreviewService,
                                        @Qualifier("sdkBedrockLlmClient") LlmClient llmClient,
                                        StackedSummaryPromptProvider promptProvider,
                                        @Value("${stacked.max-input-tokens:100000}") int maxInputTokens) {
        this.splitPreviewService = splitPreviewService;
        this.llmClient = llmClient;
        this.promptProvider = promptProvider;
        this.maxInputTokens = maxInputTokens;
    }

    public StackedGenerationResult generate(String memberId, String fileId, String summaryModelId) {
        List<Chunk> chunks = splitPreviewService.preview(memberId, fileId);
        if (chunks.size() <= 1) {
            // 청크 1개면 요약이 무의미 — v4와 동일하게 원문으로 바로 생성 (설계 문서 §2)
            String text = chunks.isEmpty() ? "" : chunks.get(0).getText();
            return new StackedGenerationResult(chunks.size(),
                    llmClient.generateQuizCommandsFromMarkdown(text), List.of());
        }

        List<SummaryStep> steps = new ArrayList<>();
        String summary = summarizeStep(summaryModelId, steps,
                promptProvider.firstUserPrompt(chunks.get(0).getText(), chunks.get(1).getText()));
        for (int i = 2; i < chunks.size(); i++) {
            String nextChunk = chunks.get(i).getText();
            summary = ensureWithinBudget(summaryModelId, steps, summary, nextChunk);
            summary = summarizeStep(summaryModelId, steps,
                    promptProvider.rollingUserPrompt(summary, nextChunk));
        }
        return new StackedGenerationResult(chunks.size(),
                llmClient.generateQuizCommandsFromMarkdown(summary), steps);
    }

    private String summarizeStep(String modelId, List<SummaryStep> steps, String userPrompt) {
        long start = System.nanoTime();
        String summary = llmClient.summarize(modelId, promptProvider.systemPrompt(), userPrompt);
        long durationMs = (System.nanoTime() - start) / 1_000_000;
        steps.add(new SummaryStep(steps.size() + 1, modelId,
                estimateTokens(userPrompt), estimateTokens(summary), durationMs, summary));
        log.info("적층 요약 단계 완료 [step={}, model={}, inTok≈{}, outTok≈{}, {}ms]",
                steps.size(), modelId, estimateTokens(userPrompt), estimateTokens(summary), durationMs);
        return summary;
    }

    // 다음 호출 입력(요약+청크) 추정치가 마진을 넘으면 요약만 재압축 1회 — 그래도 넘으면 실험 중단
    private String ensureWithinBudget(String modelId, List<SummaryStep> steps,
                                      String summary, String nextChunk) {
        if (estimateTokens(summary) + estimateTokens(nextChunk) <= maxInputTokens) {
            return summary;
        }
        String compressed = summarizeStep(modelId, steps, promptProvider.compressUserPrompt(summary));
        if (estimateTokens(compressed) + estimateTokens(nextChunk) > maxInputTokens) {
            throw new IllegalStateException("재압축 후에도 입력 토큰 마진 초과: " + maxInputTokens);
        }
        return compressed;
    }

    // 휴리스틱 토큰 추정 — ASCII 4자/토큰, 비ASCII(한글 등) 2자/토큰.
    // DEV-414 초안의 HeuristicTokenCounter와 동일 계수였으나 재작성판에서 삭제돼 실험 모듈에 내장한다.
    static int estimateTokens(String text) {
        int ascii = 0;
        int nonAscii = 0;
        for (int i = 0; i < text.length(); i++) {
            if (text.charAt(i) < 128) {
                ascii++;
            } else {
                nonAscii++;
            }
        }
        return ceilDiv(ascii, ASCII_CHARS_PER_TOKEN) + ceilDiv(nonAscii, NON_ASCII_CHARS_PER_TOKEN);
    }

    private static int ceilDiv(int amount, int perToken) {
        return (amount + perToken - 1) / perToken;
    }
}
