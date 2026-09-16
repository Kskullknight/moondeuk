package kr.moondeuk.api.review.generation.application;

import kr.moondeuk.api.review.generation.application.dto.StackedGenerationResult;
import kr.moondeuk.api.review.generation.application.dto.StackedOverrides;
import kr.moondeuk.api.review.generation.application.dto.StackedGenerationResult.BoundaryDecision;
import kr.moondeuk.api.review.generation.application.dto.StackedGenerationResult.SegmentPlan;
import kr.moondeuk.api.review.generation.application.dto.StackedGenerationResult.SummaryStep;
import kr.moondeuk.api.review.generation.application.dto.SegmentGeneration;
import kr.moondeuk.api.review.generation.application.dto.SegmentSpec;
import kr.moondeuk.api.review.generation.domain.TokenEstimator;
import kr.moondeuk.api.review.generation.domain.VectorMath;
import kr.moondeuk.api.review.generation.infrastructure.ai.EmbeddingClient;
import kr.moondeuk.api.review.generation.infrastructure.ai.LlmClient;
import kr.moondeuk.api.review.generation.infrastructure.ai.StackedSummaryPromptProvider;
import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.chunk.Chunk;
import kr.moondeuk.api.review.quiz.domain.QuizCommand;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;

// DEV-415 적층(롤링 요약) 생성 실험 — 프로덕션 v4 경로와 완전 분리, 아무것도 저장하지 않는다.
// 청크 분할·소유권 검증은 SplitPreviewService를 재사용한다 (DEV-414 결과물).
//
// 세그먼트 분할(2026-08-11, 2026-08-12 복원): 요약과 다음 청크의 임베딩 유사도가 세그먼트 내
// 기준선 대비 급락(α×이동평균 미만)하면 주제 경계로 보고 — 세그먼트를 마감한 뒤
// 다음 청크부터 롤링을 재개한다. 최종 문항은 세그먼트별 생성 결과의 합집합.
//
// 요약의 역할(2026-08-12 변경): 경계 신호·맥락 운반용 손실 압축 — 목표 길이를 "세그먼트 청크들의
// 평균 문자 수"에 고정해 청크 크기 수준을 유지한다. 요약 길이를 목표 계산에 넣으면 지시를
// 무시하는 모델의 초과분이 다음 목표를 키우는 되먹임이 생긴다 (Nova Lite 실측: 출력이
// 1.6k→5.3k→7.6k→8192캡 폭주). 같은 이유로 호출별 출력 하드캡도 목표에서 유도한다.
// 퀴즈 생성은 요약이 아니라 세그먼트의 원본 청크를 이어붙여 수행한다 (요약 손실 비전이).
@Slf4j
@Service
public class StackedQuizGenerationService {

    private final SplitPreviewService splitPreviewService;
    private final LlmClient llmClient;
    private final EmbeddingClient embeddingClient;
    private final StackedSummaryPromptProvider promptProvider;
    private final SegmentQuizGenerator segmentQuizGenerator;
    private final int maxInputTokens;
    private final double boundaryAlpha;
    private final int minSegmentChunks;
    private final int totalQuizBudget;
    private final double summaryTargetRatio;

    public StackedQuizGenerationService(SplitPreviewService splitPreviewService,
                                        @Qualifier("sdkBedrockLlmClient") LlmClient llmClient,
                                        EmbeddingClient embeddingClient,
                                        StackedSummaryPromptProvider promptProvider,
                                        SegmentQuizGenerator segmentQuizGenerator,
                                        @Value("${stacked.max-input-tokens:100000}") int maxInputTokens,
                                        @Value("${stacked.boundary.alpha:0.75}") double boundaryAlpha,
                                        @Value("${stacked.boundary.min-segment-chunks:2}") int minSegmentChunks,
                                        @Value("${stacked.quiz.total-budget:30}") int totalQuizBudget,
                                        @Value("${stacked.summary.target-ratio:0.4}") double summaryTargetRatio) {
        this.splitPreviewService = splitPreviewService;
        this.llmClient = llmClient;
        this.embeddingClient = embeddingClient;
        this.promptProvider = promptProvider;
        this.segmentQuizGenerator = segmentQuizGenerator;
        this.maxInputTokens = maxInputTokens;
        this.boundaryAlpha = boundaryAlpha;
        this.minSegmentChunks = minSegmentChunks;
        this.totalQuizBudget = totalQuizBudget;
        this.summaryTargetRatio = summaryTargetRatio;
    }

    public StackedGenerationResult generate(String memberId, String fileId, String summaryModelId) {
        return generate(memberId, fileId, summaryModelId, null, null, null);
    }

    // minChars/maxChars/forceMergeChars는 청크 크기 실험용 오버라이드 — null이면 스플리터 기본값
    // (min 300자·max 3,000자·강제 병합 100자). 검증은 병합 전략 생성자가 담당 (split-preview와 동일)
    public StackedGenerationResult generate(String memberId, String fileId, String summaryModelId,
                                            Integer minChars, Integer maxChars, Integer forceMergeChars) {
        return generateFromChunks(splitPreviewService.preview(memberId, fileId, minChars, maxChars, forceMergeChars),
                summaryModelId);
    }

    // 이미 분할된 청크로 Refine 파이프라인을 돌린다 — 워크벤치(DEV-442)가 분할을 공유해 다른 파이프라인과 비교할 때의 진입점
    public StackedGenerationResult generateFromChunks(List<Chunk> chunks, String summaryModelId) {
        return generateFromChunks(chunks, summaryModelId, null);
    }

    // generationModelId가 null이면 프로덕션 기본 모델 — 워크벤치가 생성 모델을 실험 변수로 바꿀 때만 지정
    public StackedGenerationResult generateFromChunks(List<Chunk> chunks, String summaryModelId,
                                                      String generationModelId) {
        return generateFromChunks(chunks, summaryModelId, generationModelId, StackedOverrides.NONE);
    }

    // overrides: 요청 단위 예산·경계 파라미터(null 필드는 프로퍼티) — 워크벤치가 네 파이프라인의 문항 예산을 통일할 때 쓴다
    public StackedGenerationResult generateFromChunks(List<Chunk> chunks, String summaryModelId,
                                                      String generationModelId, StackedOverrides overrides) {
        StackedOverrides safe = overrides == null ? StackedOverrides.NONE : overrides;
        int budget = safe.totalBudget() != null ? safe.totalBudget() : totalQuizBudget;
        double alpha = safe.boundaryAlpha() != null ? safe.boundaryAlpha() : boundaryAlpha;
        int minChunks = safe.minSegmentChunks() != null ? safe.minSegmentChunks() : minSegmentChunks;
        if (chunks.size() <= 1) {
            // 청크 1개면 요약이 무의미 — v4와 동일하게 원문으로 바로 생성 (설계 문서 §2)
            String text = chunks.isEmpty() ? "" : chunks.get(0).getText();
            List<QuizCommand> quizzes = generationModelId == null
                    ? llmClient.generateQuizCommandsFromMarkdown(text)
                    : llmClient.generateQuizCommandsFromMarkdown(generationModelId, text, null);
            return new StackedGenerationResult(chunks.size(), chunks.size(), quizzes, List.of(), List.of(), List.of(),
                    List.of());
        }

        List<SegmentDraft> drafts = new ArrayList<>();
        List<SummaryStep> steps = new ArrayList<>();
        List<BoundaryDecision> boundaries = new ArrayList<>();
        List<Double> segmentSims = new ArrayList<>();
        int segment = 1;
        int segmentStart = 0;
        int segmentChunkCount = 1;
        int segmentChunkChars = chunks.get(0).getText().length();
        // 세그먼트 시작은 청크 단독 요약 (2026-08-12 구조 변경 — 두 청크를 붙여 요약하지 않는다).
        // 이후 청크는 전부 동일한 루프(유사도 측정 → 판정 → 롤링)를 탄다
        String summary = soloSummarize(summaryModelId, segment, steps, chunks.get(0).getText());

        int i = 1;
        while (i < chunks.size()) {
            String nextChunk = chunks.get(i).getText();
            double sim = cosine(embeddingClient.embed(summary), embeddingClient.embed(nextChunk));
            // 세그먼트 첫 측정(두 번째 청크)은 기준선에만 편입 — 세 번째 청크부터 판정.
            // minSegmentChunks 조건은 상향 설정(3+) 시 초반 판정을 미루는 안전판으로만 남긴다
            boolean judged = segmentChunkCount >= minChunks && !segmentSims.isEmpty();
            Double baseline = segmentSims.isEmpty() ? null : mean(segmentSims);
            Double threshold = baseline == null ? null : alpha * baseline;
            boolean boundary = judged && sim < threshold;
            boundaries.add(new BoundaryDecision(i, sim, baseline, threshold, boundary));
            log.info("적층 경계 판정 [seg={}, chunk={}, sim={}, baseline={}, boundary={}]",
                    segment, i, round4(sim), baseline == null ? "-" : round4(baseline), boundary);

            if (boundary) {
                // 세그먼트 마감 — 생성은 전 세그먼트 확정 후 배분과 함께 한다. 여기선 초안만 수집.
                // 경계 청크는 단독 요약으로 새 세그먼트를 시작한다 (마지막 청크여도 동일 — 특수 케이스 없음)
                drafts.add(new SegmentDraft(segmentStart, i, summary));
                segment++;
                segmentSims.clear();
                segmentStart = i;
                segmentChunkCount = 1;
                segmentChunkChars = nextChunk.length();
                summary = soloSummarize(summaryModelId, segment, steps, nextChunk);
                i++;
            } else {
                segmentSims.add(sim);
                // 목표 = 세그먼트 청크 평균 × 배율 — 요약 길이는 계산에서 제외한다(불복종 되먹임 차단)
                int target = (int) ((segmentChunkChars + nextChunk.length()) / (segmentChunkCount + 1)
                        * summaryTargetRatio);
                summary = ensureWithinBudget(summaryModelId, segment, steps, summary, nextChunk, outputCap(target));
                summary = summarizeStep(summaryModelId, segment, steps,
                        promptProvider.rollingUserPrompt(summary, nextChunk, target), outputCap(target));
                segmentChunkChars += nextChunk.length();
                segmentChunkCount++;
                i++;
            }
        }
        // 모든 세그먼트가 단독 요약으로 시작하므로 마지막 세그먼트도 항상 요약을 갖는다
        drafts.add(new SegmentDraft(segmentStart, chunks.size(), summary));

        // 배분(전역 1회)·생성(세그먼트 원문)은 파이프라인 공통 꼬리 — SegmentQuizGenerator (DEV-442 추출)
        List<SegmentSpec> specs = drafts.stream()
                .map(draft -> new SegmentSpec(draft.start(), draft.end(), draft.allocationInput()))
                .toList();
        SegmentGeneration generation = segmentQuizGenerator.generate(chunks, specs, budget, generationModelId);
        return new StackedGenerationResult(chunks.size(), segment, generation.allQuizzes(), steps, boundaries,
                generation.plans(), generation.calls());
    }

    // 세그먼트 초안 — [start, end)는 0-base 청크 범위, allocationInput은 세그먼트 최종 요약
    private record SegmentDraft(int start, int end, String allocationInput) {
    }

    private String summarizeStep(String modelId, int segment, List<SummaryStep> steps, String userPrompt,
                                 int maxOutputTokens) {
        long start = System.nanoTime();
        String summary = llmClient.summarize(modelId, promptProvider.systemPrompt(), userPrompt, maxOutputTokens);
        long durationMs = (System.nanoTime() - start) / 1_000_000;
        steps.add(new SummaryStep(steps.size() + 1, segment, modelId,
                estimateTokens(userPrompt), estimateTokens(summary), durationMs, summary));
        log.info("적층 요약 단계 완료 [step={}, seg={}, model={}, inTok≈{}, outTok≈{}, {}ms]",
                steps.size(), segment, modelId, estimateTokens(userPrompt), estimateTokens(summary), durationMs);
        return summary;
    }

    // 다음 호출 입력(요약+청크) 추정치가 마진을 넘으면 요약만 재압축 1회 — 그래도 넘으면 실험 중단
    private String ensureWithinBudget(String modelId, int segment, List<SummaryStep> steps,
                                      String summary, String nextChunk, int maxOutputTokens) {
        if (estimateTokens(summary) + estimateTokens(nextChunk) <= maxInputTokens) {
            return summary;
        }
        String compressed = summarizeStep(modelId, segment, steps,
                promptProvider.compressUserPrompt(summary), maxOutputTokens);
        if (estimateTokens(compressed) + estimateTokens(nextChunk) > maxInputTokens) {
            throw new IllegalStateException("재압축 후에도 입력 토큰 마진 초과: " + maxInputTokens);
        }
        return compressed;
    }

    // 세그먼트 시작 청크의 단독 요약 — 요약이 아직 없어 재압축 구제가 불가능하므로,
    // 호출 전 마진 검증만으로 중단한다. 목표 길이 = 청크 문자 수 × 배율 (손실 압축)
    private String soloSummarize(String modelId, int segment, List<SummaryStep> steps, String chunkText) {
        if (estimateTokens(chunkText) > maxInputTokens) {
            throw new IllegalStateException("단독 요약 청크가 입력 토큰 마진 초과: " + maxInputTokens);
        }
        int target = (int) (chunkText.length() * summaryTargetRatio);
        return summarizeStep(modelId, segment, steps,
                promptProvider.firstUserPrompt(chunkText, target), outputCap(target));
    }

    private static int outputCap(int targetChars) {
        return TokenEstimator.summaryOutputCap(targetChars);
    }

    // 순수 연산은 generation.domain으로 옮겼다 — 기존 호출·테스트 호환용 위임
    static double cosine(float[] a, float[] b) {
        return VectorMath.cosine(a, b);
    }

    private static double mean(List<Double> values) {
        return values.stream().mapToDouble(Double::doubleValue).average().orElse(0);
    }

    private static double round4(double value) {
        return Math.round(value * 10_000.0) / 10_000.0;
    }

    static int estimateTokens(String text) {
        return TokenEstimator.estimateTokens(text);
    }
}
