package kr.moondeuk.api.review.generation.application;

import kr.moondeuk.api.review.generation.application.dto.LlmCallRecord;
import kr.moondeuk.api.review.generation.application.dto.SegmentGeneration;
import kr.moondeuk.api.review.generation.application.dto.SegmentGeneration.SegmentQuizzes;
import kr.moondeuk.api.review.generation.application.dto.SegmentImportance;
import kr.moondeuk.api.review.generation.application.dto.SegmentSpec;
import kr.moondeuk.api.review.generation.domain.TokenEstimator;
import kr.moondeuk.api.review.generation.infrastructure.ai.LlmClient;
import kr.moondeuk.api.review.generation.infrastructure.ai.StackedSummaryPromptProvider;
import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.chunk.Chunk;
import kr.moondeuk.api.review.quiz.domain.QuizCommand;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Collectors;

// 세그먼트 → 중요도 평가(LLM 1회) → 문항 수 산출(코드) → 세그먼트별 원문 기반 생성 — 청킹 실험 파이프라인들이 공유하는 꼬리 (DEV-442).
//
// 역할 분담: LLM은 잘하는 일(세그먼트별 상대 중요도 판단)만 하고, 예산 합계·세그먼트 상한은 코드가 지킨다.
// 이전 방식(LLM에게 키워드 목록을 예산 안에서 배분하라고 지시)은 예산을 3~4배 넘기고 앞에서부터 절단돼 후반부가 통째로
// 비는 결과를 냈다 (실측: 예산 25에 95개 배분 → 뒤 세그먼트 전부 0문항).
// 생성 입력은 요약이 아니라 세그먼트의 원본 청크를 이어붙인 것 — 요약 손실이 문항 품질로 전이되지 않는다.
@Slf4j
@Component
public class SegmentQuizGenerator {

    private final LlmClient llmClient;
    private final StackedSummaryPromptProvider promptProvider;
    private final int maxPerSegment;

    @org.springframework.beans.factory.annotation.Autowired
    public SegmentQuizGenerator(LlmClient llmClient,
                                StackedSummaryPromptProvider promptProvider,
                                @Value("${stacked.quiz.max-per-segment:8}") int maxPerSegment) {
        this.llmClient = llmClient;
        this.promptProvider = promptProvider;
        this.maxPerSegment = maxPerSegment;
    }

    // 테스트 편의 — 세그먼트 상한 기본 8
    SegmentQuizGenerator(LlmClient llmClient, StackedSummaryPromptProvider promptProvider) {
        this(llmClient, promptProvider, 8);
    }

    // 평가·생성 모델 — 운영(적층 미리보기)은 GenerationModels.generation(), 워크벤치는 슬롯 실험 변수 (DEV-596: null 금지)
    public SegmentGeneration generate(List<Chunk> chunks, List<SegmentSpec> segments, int totalBudget,
                                      String generationModelId) {
        return generate(chunks, segments, totalBudget, generationModelId, generationModelId);
    }

    // importanceModelId: 세그먼트 중요도 평가(rateSegments) 전용 모델 — 워크벤치가 호출 역할별로 모델을 달리 고를 때 쓴다 (null = 프로덕션 기본)
    public SegmentGeneration generate(List<Chunk> chunks, List<SegmentSpec> segments, int totalBudget,
                                      String generationModelId, String importanceModelId) {
        List<LlmCallRecord> calls = new ArrayList<>();
        List<String> allocationInputs = segments.stream().map(SegmentSpec::allocationInput).toList();

        String rateUserPrompt = promptProvider.allocateUserPrompt(allocationInputs, totalBudget);
        long rateStart = System.nanoTime();
        List<SegmentImportance> importance = llmClient.rateSegments(importanceModelId,
                promptProvider.allocateSystemPrompt(), rateUserPrompt, segments.size());
        calls.add(new LlmCallRecord("allocate", null, importanceModelId, TokenEstimator.estimateTokens(rateUserPrompt),
                TokenEstimator.estimateTokens(importance.stream().map(SegmentImportance::reason)
                        .collect(Collectors.joining())), elapsedMs(rateStart)));

        List<Integer> weights = importance.stream().map(SegmentImportance::weight).toList();
        List<Integer> allocated = allocateCounts(weights, totalBudget, maxPerSegment);
        log.info("세그먼트 문항 배분 [예산={}, 가중치={}, 배분={}]", totalBudget, weights, allocated);

        List<SegmentQuizzes> results = new ArrayList<>();
        for (int s = 0; s < segments.size(); s++) {
            SegmentImportance rating = importance.get(s);
            String instruction = promptProvider.countInstruction(allocated.get(s)) + "\n\n"
                    + promptProvider.generationContext(allocationInputs, s + 1);
            results.add(generateSegment(chunks, segments.get(s), s + 1, allocated.get(s), rating.weight(),
                    rating.reason(), instruction, generationModelId, calls));
        }
        return new SegmentGeneration(results, calls);
    }

    // 비례 생성 — 중요도 평가(LLM) 없이 세그먼트 글자 수를 가중치로 예산을 나누고 원문으로 바로 생성한다.
    // 워크벤치 문장 파이프라인용: 청킹 효과만 보기 위해 요약·맥락 지시문을 붙이지 않는다(지시문은 문항 수뿐). weight 0·reason null.
    public SegmentGeneration generateProportional(List<Chunk> chunks, List<SegmentSpec> segments, int totalBudget,
                                                  String generationModelId) {
        List<LlmCallRecord> calls = new ArrayList<>();
        List<Integer> weights = segments.stream()
                .map(spec -> joinChunks(chunks, spec.chunkStart(), spec.chunkEnd()).length())
                .toList();
        List<Integer> allocated = allocateCounts(weights, totalBudget, maxPerSegment);
        log.info("세그먼트 문항 비례 배분 [예산={}, 글자수={}, 배분={}]", totalBudget, weights, allocated);

        List<SegmentQuizzes> results = new ArrayList<>();
        for (int s = 0; s < segments.size(); s++) {
            results.add(generateSegment(chunks, segments.get(s), s + 1, allocated.get(s), 0, null,
                    promptProvider.countInstruction(allocated.get(s)), generationModelId, calls));
        }
        return new SegmentGeneration(results, calls);
    }

    // 세그먼트 하나 생성 — 두 경로가 공유하는 0문항 건너뛰기·배분 수 절단·호출 기록 규칙
    private SegmentQuizzes generateSegment(List<Chunk> chunks, SegmentSpec spec, int segmentNo, int count, int weight,
                                           String reason, String instruction, String generationModelId,
                                           List<LlmCallRecord> calls) {
        // 0문항 세그먼트는 출제 가치 없음 — 생성 호출 없이 빈 결과
        if (count == 0) {
            return new SegmentQuizzes(segmentNo, spec.chunkStart(), spec.chunkEnd(), weight, reason, 0, List.of());
        }
        String markdown = joinChunks(chunks, spec.chunkStart(), spec.chunkEnd());
        long generateStart = System.nanoTime();
        List<QuizCommand> generated = llmClient.generateQuizCommandsFromMarkdown(generationModelId, markdown,
                instruction);
        long durationMs = elapsedMs(generateStart);
        // 배분 수 계약을 코드가 강제 — 초과분은 절단하되 조용히 넘어가지 않는다
        if (generated.size() > count) {
            log.warn("배분 수 초과 생성 절단 [seg={}, 배분={}, 생성={}]", segmentNo, count, generated.size());
            generated = generated.subList(0, count);
        }
        calls.add(new LlmCallRecord("generate", segmentNo, generationModelId,
                TokenEstimator.estimateTokens(markdown) + TokenEstimator.estimateTokens(instruction),
                estimateQuizTokens(generated), durationMs));
        return new SegmentQuizzes(segmentNo, spec.chunkStart(), spec.chunkEnd(), weight, reason, count, generated);
    }

    // 가중치 비율로 예산을 나눈다 (최대 잉여 반올림, 동률은 앞 세그먼트). weight 0은 항상 0문항.
    // 세그먼트당 상한(cap)을 넘는 몫은 상한 아래의 다른 세그먼트에 가중치 순으로 넘긴다 — 받을 곳이 없으면 예산을 남긴다.
    // 가중치가 전부 0이면(모델이 판단을 포기) 균등 배분으로 후퇴한다.
    static List<Integer> allocateCounts(List<Integer> weights, int budget, int cap) {
        int n = weights.size();
        if (n == 0 || budget <= 0) {
            return weights.stream().map(w -> 0).toList();
        }
        List<Integer> effective = weights.stream().allMatch(w -> w <= 0)
                ? weights.stream().map(w -> 1).toList() : weights;
        int totalWeight = effective.stream().mapToInt(Integer::intValue).sum();

        int[] counts = new int[n];
        double[] fraction = new double[n];
        int assigned = 0;
        for (int i = 0; i < n; i++) {
            double exact = (double) effective.get(i) * budget / totalWeight;
            counts[i] = (int) Math.floor(exact);
            fraction[i] = exact - counts[i];
            assigned += counts[i];
        }
        List<Integer> byFraction = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            byFraction.add(i);
        }
        byFraction.sort(Comparator.<Integer>comparingDouble(i -> -fraction[i]).thenComparingInt(i -> i));
        for (int k = 0; assigned < budget && k < n; k++) {
            int i = byFraction.get(k);
            if (effective.get(i) > 0) {
                counts[i]++;
                assigned++;
            }
        }

        // 상한 적용 후 넘친 몫을 가중치 순으로 재분배
        int overflow = 0;
        for (int i = 0; i < n; i++) {
            if (counts[i] > cap) {
                overflow += counts[i] - cap;
                counts[i] = cap;
            }
        }
        List<Integer> byWeight = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            byWeight.add(i);
        }
        byWeight.sort(Comparator.<Integer>comparingInt(i -> -effective.get(i)).thenComparingInt(i -> i));
        boolean placed = true;
        while (overflow > 0 && placed) {
            placed = false;
            for (int i : byWeight) {
                if (overflow > 0 && effective.get(i) > 0 && counts[i] < cap) {
                    counts[i]++;
                    overflow--;
                    placed = true;
                }
            }
        }
        if (overflow > 0) {
            log.warn("세그먼트 상한으로 예산 {}개를 배분하지 못함 [cap={}]", overflow, cap);
        }
        List<Integer> result = new ArrayList<>();
        for (int c : counts) {
            result.add(c);
        }
        return result;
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
