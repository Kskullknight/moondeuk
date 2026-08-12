package kr.moondeuk.api.review.generation.application;

import kr.moondeuk.api.review.generation.application.dto.StackedGenerationResult;
import kr.moondeuk.api.review.generation.application.dto.StackedGenerationResult.BoundaryDecision;
import kr.moondeuk.api.review.generation.application.dto.StackedGenerationResult.SegmentPlan;
import kr.moondeuk.api.review.generation.application.dto.StackedGenerationResult.SummaryStep;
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
import java.util.stream.Collectors;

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

    private static final int ASCII_CHARS_PER_TOKEN = 4;
    private static final int NON_ASCII_CHARS_PER_TOKEN = 2;

    private final SplitPreviewService splitPreviewService;
    private final LlmClient llmClient;
    private final EmbeddingClient embeddingClient;
    private final StackedSummaryPromptProvider promptProvider;
    private final int maxInputTokens;
    private final double boundaryAlpha;
    private final int minSegmentChunks;
    private final int totalQuizBudget;
    private final double summaryTargetRatio;

    public StackedQuizGenerationService(SplitPreviewService splitPreviewService,
                                        @Qualifier("sdkBedrockLlmClient") LlmClient llmClient,
                                        EmbeddingClient embeddingClient,
                                        StackedSummaryPromptProvider promptProvider,
                                        @Value("${stacked.max-input-tokens:100000}") int maxInputTokens,
                                        @Value("${stacked.boundary.alpha:0.75}") double boundaryAlpha,
                                        @Value("${stacked.boundary.min-segment-chunks:2}") int minSegmentChunks,
                                        @Value("${stacked.quiz.total-budget:30}") int totalQuizBudget,
                                        @Value("${stacked.summary.target-ratio:0.4}") double summaryTargetRatio) {
        this.splitPreviewService = splitPreviewService;
        this.llmClient = llmClient;
        this.embeddingClient = embeddingClient;
        this.promptProvider = promptProvider;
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
        return runPipeline(splitPreviewService.preview(memberId, fileId, minChars, maxChars, forceMergeChars),
                summaryModelId);
    }

    // 테스트 편의용 raw 경로 — 업로드·파일 조회 없이 원문 마크다운으로 동일 파이프라인을 실행한다
    public StackedGenerationResult generateFromMarkdown(String markdown, String summaryModelId,
                                                        Integer minChars, Integer maxChars,
                                                        Integer forceMergeChars) {
        return runPipeline(splitPreviewService.previewRaw(markdown, minChars, maxChars, forceMergeChars),
                summaryModelId);
    }

    private StackedGenerationResult runPipeline(List<Chunk> chunks, String summaryModelId) {
        if (chunks.size() <= 1) {
            // 청크 1개면 요약이 무의미 — v4와 동일하게 원문으로 바로 생성 (설계 문서 §2)
            String text = chunks.isEmpty() ? "" : chunks.get(0).getText();
            return new StackedGenerationResult(chunks.size(), chunks.size(),
                    llmClient.generateQuizCommandsFromMarkdown(text), List.of(), List.of(), List.of());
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
            boolean judged = segmentChunkCount >= minSegmentChunks && !segmentSims.isEmpty();
            Double baseline = segmentSims.isEmpty() ? null : mean(segmentSims);
            Double threshold = baseline == null ? null : boundaryAlpha * baseline;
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

        // 배분: 전체 세그먼트 요약을 한 번에 보고 총 예산 내에서 키워드를 전역 배분 (세그먼트 간 중복 방지)
        List<String> allocationInputs = drafts.stream().map(SegmentDraft::allocationInput).toList();
        List<List<String>> keywordsBySegment = enforceBudget(llmClient.allocateQuizKeywords(
                promptProvider.allocateSystemPrompt(),
                promptProvider.allocateUserPrompt(allocationInputs, totalQuizBudget),
                drafts.size()));

        // 생성: 세그먼트 원문 + 키워드 지시(키워드당 1문제) + 문서 전체 개요(전역 맥락 복원) —
        // 키워드 0개 세그먼트는 출제 가치 없음, 스킵
        List<QuizCommand> allQuizzes = new ArrayList<>();
        List<SegmentPlan> plans = new ArrayList<>();
        for (int s = 0; s < drafts.size(); s++) {
            SegmentDraft draft = drafts.get(s);
            List<String> keywords = keywordsBySegment.get(s);
            plans.add(new SegmentPlan(s + 1, draft.start(), draft.end(), keywords));
            if (keywords.isEmpty()) {
                continue;
            }
            List<QuizCommand> generated = llmClient.generateQuizCommandsFromMarkdown(
                    joinChunks(chunks, draft.start(), draft.end()),
                    promptProvider.countInstruction(keywords.size()) + "\n\n"
                            + promptProvider.generationContext(allocationInputs, s + 1));
            // 키워드당 1문제 계약을 코드가 강제 — 초과분은 절단하되 조용히 넘어가지 않는다
            if (generated.size() > keywords.size()) {
                log.warn("키워드 수 초과 생성 절단 [seg={}, 키워드={}, 생성={}]",
                        s + 1, keywords.size(), generated.size());
                generated = generated.subList(0, keywords.size());
            }
            allQuizzes.addAll(generated);
        }
        return new StackedGenerationResult(chunks.size(), segment, allQuizzes, steps, boundaries, plans);
    }

    // 총량 보장은 프롬프트가 아니라 코드가 한다 — 배분이 예산을 넘기면 앞 세그먼트부터 남은 예산까지만
    // 남긴다 (실측: 프롬프트 지시만으로는 예산 30에 51문제가 나옴)
    private List<List<String>> enforceBudget(List<List<String>> keywordsBySegment) {
        int total = keywordsBySegment.stream().mapToInt(List::size).sum();
        if (total <= totalQuizBudget) {
            return keywordsBySegment;
        }
        log.warn("배분 예산 초과 절단 [예산={}, 배분={}]", totalQuizBudget, total);
        List<List<String>> trimmed = new ArrayList<>();
        int remaining = totalQuizBudget;
        for (List<String> keywords : keywordsBySegment) {
            int keep = Math.min(keywords.size(), remaining);
            trimmed.add(keywords.subList(0, keep));
            remaining -= keep;
        }
        return trimmed;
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

    // 요약 출력 하드캡 = 목표 문자 수 × 1.5토큰 (하한 512) — 한국어 최악 토크나이저(Nova 실측
    // 1자 ≈ 1.3토큰) 기준으로도 목표 길이 요약은 잘리지 않고, 목표를 크게 초과하는 폭주만 차단.
    // 추론 모델이 생각 토큰으로 상한을 소모해 텍스트가 비면 summarize가 전역 상한으로 1회 재시도한다.
    private static int outputCap(int targetChars) {
        return Math.max(512, targetChars * 3 / 2);
    }

    // 세그먼트 원본 복원 [from, to) — 구분자는 스플리터 병합(JOIN)과 동일한 빈 줄
    private static String joinChunks(List<Chunk> chunks, int from, int to) {
        return chunks.subList(from, to).stream()
                .map(Chunk::getText)
                .collect(Collectors.joining("\n\n"));
    }

    static double cosine(float[] a, float[] b) {
        double dot = 0;
        double normA = 0;
        double normB = 0;
        for (int i = 0; i < a.length; i++) {
            dot += a[i] * b[i];
            normA += a[i] * a[i];
            normB += b[i] * b[i];
        }
        if (normA == 0 || normB == 0) {
            return 0;
        }
        return dot / (Math.sqrt(normA) * Math.sqrt(normB));
    }

    private static double mean(List<Double> values) {
        return values.stream().mapToDouble(Double::doubleValue).average().orElse(0);
    }

    private static double round4(double value) {
        return Math.round(value * 10_000.0) / 10_000.0;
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
