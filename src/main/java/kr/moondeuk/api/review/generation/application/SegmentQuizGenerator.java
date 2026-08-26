package kr.moondeuk.api.review.generation.application;

import kr.moondeuk.api.review.generation.application.dto.LlmCallRecord;
import kr.moondeuk.api.review.generation.application.dto.SegmentGeneration;
import kr.moondeuk.api.review.generation.application.dto.SegmentGeneration.SegmentQuizzes;
import kr.moondeuk.api.review.generation.application.dto.SegmentSpec;
import kr.moondeuk.api.review.generation.domain.TokenEstimator;
import kr.moondeuk.api.review.generation.infrastructure.ai.LlmClient;
import kr.moondeuk.api.review.generation.infrastructure.ai.StackedSummaryPromptProvider;
import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.chunk.Chunk;
import kr.moondeuk.api.review.quiz.domain.QuizCommand;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

// 세그먼트 → 전역 키워드 배분(1회) → 세그먼트별 원문 기반 생성 — 청킹 실험 파이프라인들이 공유하는 꼬리 (DEV-442).
// StackedQuizGenerationService(Refine)에서 그대로 추출했다. 세그먼트를 어떻게 만들었는지는 모른다.
//
// 배분은 전체 세그먼트 설명을 한 번에 보고 총 예산 안에서 키워드를 나눈다 (세그먼트 간 중복 출제 방지).
// 생성 입력은 요약이 아니라 세그먼트의 원본 청크를 이어붙인 것 — 요약 손실이 문항 품질로 전이되지 않는다.
// 총량 보장은 프롬프트가 아니라 코드가 한다 (실측: 지시만으로는 예산 30에 51문제).
@Slf4j
@Component
public class SegmentQuizGenerator {

    private final LlmClient llmClient;
    private final StackedSummaryPromptProvider promptProvider;

    public SegmentQuizGenerator(@Qualifier("sdkBedrockLlmClient") LlmClient llmClient,
                                StackedSummaryPromptProvider promptProvider) {
        this.llmClient = llmClient;
        this.promptProvider = promptProvider;
    }

    public SegmentGeneration generate(List<Chunk> chunks, List<SegmentSpec> segments, int totalBudget) {
        return generate(chunks, segments, totalBudget, null);
    }

    // generationModelId가 null이면 프로덕션 기본 모델(기존 경로), 아니면 그 모델로 배분·생성 (워크벤치 실험 변수)
    public SegmentGeneration generate(List<Chunk> chunks, List<SegmentSpec> segments, int totalBudget,
                                      String generationModelId) {
        List<LlmCallRecord> calls = new ArrayList<>();
        List<String> allocationInputs = segments.stream().map(SegmentSpec::allocationInput).toList();

        String allocateUserPrompt = promptProvider.allocateUserPrompt(allocationInputs, totalBudget);
        long allocateStart = System.nanoTime();
        List<List<String>> keywordsBySegment = enforceBudget(generationModelId == null
                ? llmClient.allocateQuizKeywords(promptProvider.allocateSystemPrompt(), allocateUserPrompt, segments.size())
                : llmClient.allocateQuizKeywords(generationModelId, promptProvider.allocateSystemPrompt(),
                        allocateUserPrompt, segments.size()), totalBudget);
        calls.add(new LlmCallRecord("allocate", null, generationModelId, TokenEstimator.estimateTokens(allocateUserPrompt),
                TokenEstimator.estimateTokens(String.join(",", keywordsBySegment.stream().flatMap(List::stream).toList())),
                elapsedMs(allocateStart)));

        List<SegmentQuizzes> results = new ArrayList<>();
        for (int s = 0; s < segments.size(); s++) {
            SegmentSpec spec = segments.get(s);
            List<String> keywords = keywordsBySegment.get(s);
            // 키워드 0개 세그먼트는 출제 가치 없음 — 생성 호출 없이 빈 결과
            if (keywords.isEmpty()) {
                results.add(new SegmentQuizzes(s + 1, spec.chunkStart(), spec.chunkEnd(), keywords, List.of()));
                continue;
            }
            String markdown = joinChunks(chunks, spec.chunkStart(), spec.chunkEnd());
            String instruction = promptProvider.countInstruction(keywords.size()) + "\n\n"
                    + promptProvider.generationContext(allocationInputs, s + 1);
            long generateStart = System.nanoTime();
            List<QuizCommand> generated = generationModelId == null
                    ? llmClient.generateQuizCommandsFromMarkdown(markdown, instruction)
                    : llmClient.generateQuizCommandsFromMarkdown(generationModelId, markdown, instruction);
            long durationMs = elapsedMs(generateStart);
            // 키워드당 1문제 계약을 코드가 강제 — 초과분은 절단하되 조용히 넘어가지 않는다
            if (generated.size() > keywords.size()) {
                log.warn("키워드 수 초과 생성 절단 [seg={}, 키워드={}, 생성={}]",
                        s + 1, keywords.size(), generated.size());
                generated = generated.subList(0, keywords.size());
            }
            calls.add(new LlmCallRecord("generate", s + 1, generationModelId,
                    TokenEstimator.estimateTokens(markdown) + TokenEstimator.estimateTokens(instruction),
                    estimateQuizTokens(generated), durationMs));
            results.add(new SegmentQuizzes(s + 1, spec.chunkStart(), spec.chunkEnd(), keywords, generated));
        }
        return new SegmentGeneration(results, calls);
    }

    // 배분이 예산을 넘기면 세그먼트별로 비례 축소한다 (최대 잉여 반올림, 동률은 앞 세그먼트).
    // 앞에서부터 예산을 소진하는 방식은 뒤 세그먼트를 통째로 0으로 만들어 후반부 누락을 코드가 만들었다 (실측: 배분 95/예산 25).
    static List<List<String>> enforceBudget(List<List<String>> keywordsBySegment, int totalBudget) {
        int total = keywordsBySegment.stream().mapToInt(List::size).sum();
        if (total <= totalBudget) {
            return keywordsBySegment;
        }
        log.warn("배분 예산 초과 — 세그먼트별 비례 축소 [예산={}, 배분={}]", totalBudget, total);
        int n = keywordsBySegment.size();
        int[] keep = new int[n];
        double[] remainder = new double[n];
        int assigned = 0;
        for (int i = 0; i < n; i++) {
            double exact = (double) keywordsBySegment.get(i).size() * totalBudget / total;
            keep[i] = (int) Math.floor(exact);
            remainder[i] = exact - keep[i];
            assigned += keep[i];
        }
        // 남은 몫은 소수부가 큰 세그먼트부터 1개씩 (동률은 낮은 인덱스)
        List<Integer> order = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            order.add(i);
        }
        order.sort((a, b) -> remainder[b] != remainder[a] ? Double.compare(remainder[b], remainder[a]) : Integer.compare(a, b));
        for (int i = 0; assigned < totalBudget && i < n; i++) {
            int idx = order.get(i);
            if (keep[idx] < keywordsBySegment.get(idx).size()) {
                keep[idx]++;
                assigned++;
            }
        }
        List<List<String>> trimmed = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            trimmed.add(keywordsBySegment.get(i).subList(0, keep[i]));
        }
        return trimmed;
    }

    // 세그먼트 원본 복원 [from, to) — 구분자는 스플리터 병합(JOIN)과 동일한 빈 줄
    static String joinChunks(List<Chunk> chunks, int from, int to) {
        return chunks.subList(from, to).stream()
                .map(Chunk::getText)
                .collect(Collectors.joining("\n\n"));
    }

    private static int estimateQuizTokens(List<QuizCommand> quizzes) {
        return quizzes.stream()
                .mapToInt(quiz -> TokenEstimator.estimateTokens(quiz.question() + quiz.answer()
                        + String.join("", quiz.choices())))
                .sum();
    }

    private static long elapsedMs(long startNanos) {
        return (System.nanoTime() - startNanos) / 1_000_000;
    }
}
