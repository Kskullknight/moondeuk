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

    public StackedQuizGenerationService(SplitPreviewService splitPreviewService,
                                        @Qualifier("sdkBedrockLlmClient") LlmClient llmClient,
                                        EmbeddingClient embeddingClient,
                                        StackedSummaryPromptProvider promptProvider,
                                        @Value("${stacked.max-input-tokens:100000}") int maxInputTokens,
                                        @Value("${stacked.boundary.alpha:0.75}") double boundaryAlpha,
                                        @Value("${stacked.boundary.min-segment-chunks:2}") int minSegmentChunks,
                                        @Value("${stacked.quiz.total-budget:30}") int totalQuizBudget) {
        this.splitPreviewService = splitPreviewService;
        this.llmClient = llmClient;
        this.embeddingClient = embeddingClient;
        this.promptProvider = promptProvider;
        this.maxInputTokens = maxInputTokens;
        this.boundaryAlpha = boundaryAlpha;
        this.minSegmentChunks = minSegmentChunks;
        this.totalQuizBudget = totalQuizBudget;
    }

    public StackedGenerationResult generate(String memberId, String fileId, String summaryModelId) {
        return generate(memberId, fileId, summaryModelId, null, null, null);
    }

    // minChars/maxChars/forceMergeChars는 청크 크기 실험용 오버라이드 — null이면 스플리터 기본값
    // (min 300자·max 3,000자·강제 병합 100자). 검증은 병합 전략 생성자가 담당 (split-preview와 동일)
    public StackedGenerationResult generate(String memberId, String fileId, String summaryModelId,
                                            Integer minChars, Integer maxChars, Integer forceMergeChars) {
        List<Chunk> chunks = splitPreviewService.preview(memberId, fileId, minChars, maxChars, forceMergeChars);
        if (chunks.size() <= 1) {
            // 청크 1개면 요약이 무의미 — v4와 동일하게 원문으로 바로 생성 (설계 문서 §2)
            String text = chunks.isEmpty() ? "" : chunks.get(0).getText();
            return new StackedGenerationResult(chunks.size(), chunks.size(),
                    llmClient.generateQuizCommandsFromMarkdown(text), List.of(), List.of(), List.of());
        }

        // 첫 스텝은 요약이 없어 재압축 구제가 불가능하다 — 호출 전 검증만으로 중단한다
        if (estimateTokens(chunks.get(0).getText()) + estimateTokens(chunks.get(1).getText()) > maxInputTokens) {
            throw new IllegalStateException("첫 두 청크가 입력 토큰 마진 초과: " + maxInputTokens);
        }
        List<SegmentDraft> drafts = new ArrayList<>();
        List<SummaryStep> steps = new ArrayList<>();
        List<BoundaryDecision> boundaries = new ArrayList<>();
        List<Double> segmentSims = new ArrayList<>();
        int segment = 1;
        int segmentStart = 0;
        int segmentChunkCount = 2;
        seedPairSimilarity(boundaries, segmentSims, chunks, 0, segment);
        int segmentChunkChars = chunks.get(0).getText().length() + chunks.get(1).getText().length();
        int target = segmentChunkChars / 2;
        String summary = summarizeStep(summaryModelId, segment, steps,
                promptProvider.firstUserPrompt(chunks.get(0).getText(), chunks.get(1).getText(), target),
                outputCap(target));

        int i = 2;
        while (i < chunks.size()) {
            String nextChunk = chunks.get(i).getText();
            double sim = cosine(embeddingClient.embed(summary), embeddingClient.embed(nextChunk));
            // 기준선은 세그먼트 시작 쌍 유사도(seedPairSimilarity)가 만든다 — 세 번째 청크부터 판정.
            // minSegmentChunks 조건은 상향 설정(3+) 시 초반 판정을 미루는 안전판으로만 남긴다
            boolean judged = segmentChunkCount >= minSegmentChunks && !segmentSims.isEmpty();
            Double baseline = segmentSims.isEmpty() ? null : mean(segmentSims);
            Double threshold = baseline == null ? null : boundaryAlpha * baseline;
            boolean boundary = judged && sim < threshold;
            boundaries.add(new BoundaryDecision(i, sim, baseline, threshold, boundary));
            log.info("적층 경계 판정 [seg={}, chunk={}, sim={}, baseline={}, boundary={}]",
                    segment, i, round4(sim), baseline == null ? "-" : round4(baseline), boundary);

            if (boundary) {
                // 세그먼트 마감 — 생성은 전 세그먼트 확정 후 배분과 함께 한다. 여기선 초안만 수집
                drafts.add(new SegmentDraft(segmentStart, i, summary));
                segment++;
                segmentSims.clear();
                segmentStart = i;
                if (i + 1 < chunks.size()) {
                    seedPairSimilarity(boundaries, segmentSims, chunks, i, segment);
                    segmentChunkChars = nextChunk.length() + chunks.get(i + 1).getText().length();
                    target = segmentChunkChars / 2;
                    summary = summarizeStep(summaryModelId, segment, steps,
                            promptProvider.firstUserPrompt(nextChunk, chunks.get(i + 1).getText(), target),
                            outputCap(target));
                    segmentChunkCount = 2;
                    i += 2;
                } else {
                    // 경계 청크가 마지막 — 요약이 없는 1청크 세그먼트. 배분 입력은 원문으로 대신한다
                    drafts.add(new SegmentDraft(i, i + 1, nextChunk));
                    summary = null;
                    i++;
                }
            } else {
                segmentSims.add(sim);
                // 목표는 세그먼트 청크들의 평균 — 요약 길이는 계산에서 제외한다(불복종 되먹임 차단)
                target = (segmentChunkChars + nextChunk.length()) / (segmentChunkCount + 1);
                summary = ensureWithinBudget(summaryModelId, segment, steps, summary, nextChunk, outputCap(target));
                summary = summarizeStep(summaryModelId, segment, steps,
                        promptProvider.rollingUserPrompt(summary, nextChunk, target), outputCap(target));
                segmentChunkChars += nextChunk.length();
                segmentChunkCount++;
                i++;
            }
        }
        if (summary != null) {
            drafts.add(new SegmentDraft(segmentStart, chunks.size(), summary));
        }

        // 배분: 전체 세그먼트 요약을 한 번에 보고 총 예산 내에서 키워드를 전역 배분 (세그먼트 간 중복 방지)
        List<List<String>> keywordsBySegment = enforceBudget(llmClient.allocateQuizKeywords(
                promptProvider.allocateSystemPrompt(),
                promptProvider.allocateUserPrompt(
                        drafts.stream().map(SegmentDraft::allocationInput).toList(), totalQuizBudget),
                drafts.size()));

        // 생성: 세그먼트 원문 + 키워드 지시(키워드당 1문제) — 키워드 0개 세그먼트는 출제 가치 없음, 스킵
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
                    promptProvider.keywordInstruction(keywords));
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

    // 세그먼트 초안 — [start, end)는 0-base 청크 범위, allocationInput은 요약(1청크 세그먼트는 원문)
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

    // 세그먼트 첫 두 청크(원문끼리)의 유사도 측정 — 첫 쌍은 비교할 기준선이 없고 최소 세그먼트(2청크)
    // 규칙상 이 사이는 끊지 않으므로, 판정 없이 기준선에만 편입한다. 이 값이 기준선을 만들어
    // 세 번째 청크부터 판정이 가능해진다. 이후 판정은 요약 vs 청크 비교라 측정 대상이 다른데,
    // 요약이 목표 길이(청크 크기 수준)로 유지되므로 혼합해도 스케일 차이는 작다고 보고 실측으로 확인한다.
    private void seedPairSimilarity(List<BoundaryDecision> boundaries, List<Double> segmentSims,
                                    List<Chunk> chunks, int start, int segment) {
        double sim = cosine(embeddingClient.embed(chunks.get(start).getText()),
                embeddingClient.embed(chunks.get(start + 1).getText()));
        boundaries.add(new BoundaryDecision(start + 1, sim, null, null, false));
        segmentSims.add(sim);
        log.info("적층 세그먼트 시작 쌍 유사도 [seg={}, chunks={}·{}, sim={}]",
                segment, start, start + 1, round4(sim));
    }

    // 추론 모델(gpt-oss·DeepSeek 등)은 텍스트 전에 생각 토큰이 출력 상한을 소모한다 — 텍스트 몫과
    // 별도의 여유분. 상한은 천장일 뿐이라 추론 없는 모델의 비용에는 영향 없다 (gpt-oss 실측:
    // 여유 없는 1024 상한에서 생각 토큰이 전부 소모돼 요약 텍스트 0자 → EMPTY_SUMMARY).
    private static final int REASONING_HEADROOM_TOKENS = 2048;

    // 요약 출력 하드캡 — 목표(문자 수)를 토큰 상한으로 사용해 길이 지시를 무시하는 모델의 폭주를
    // 물리적으로 차단한다. 한국어 목표 N자 ≈ N/2 실토큰이라 N토큰 상한은 약 2배 여유. 하한 1024.
    private static int outputCap(int targetChars) {
        return Math.max(1024, targetChars) + REASONING_HEADROOM_TOKENS;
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
