package kr.moondeuk.api.review.generation.application.staged;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import org.springframework.stereotype.Component;

import kr.moondeuk.api.review.generation.application.dto.LlmCallRecord;
import kr.moondeuk.api.review.generation.domain.TokenEstimator;
import kr.moondeuk.api.review.generation.infrastructure.ai.LlmClient;
import kr.moondeuk.api.review.generation.infrastructure.ai.LlmConcurrencyLimiter;
import kr.moondeuk.api.review.generation.infrastructure.ai.LlmSchemas;
import kr.moondeuk.api.review.generation.domain.staged.ChunkOutcome.Concept;
import kr.moondeuk.api.review.generation.domain.staged.ChunkOutcome.FilterVerdict;
import kr.moondeuk.api.review.generation.domain.staged.ChunkOutcome.GeneratedQuiz;
import lombok.extern.slf4j.Slf4j;

// LLM 필터 — 생성 문항을 같은 청크 원문·개념과 함께 요청 필터 프롬프트(filterUser)로 보내 문항마다 keep/drop + 사유를 받는다.
// 규칙표 판정(ConceptQuizVerifier)과 달리 자유 프롬프트. 결과는 문항 수와 같은 길이·번호 순으로 정규화한다: 응답에 없는 번호는
// keep("판정 누락", fail-open — 필터 품질 문제로 문항을 잃지 않게), 범위 밖 번호 무시, 중복 번호는 첫 판정. 문항 0개면 호출 생략.
// 응답 JSON 이 깨지면 예외 전파 — 호출 측이 청크 FAILED 로 격리한다.
// keepPerConcept 가 있으면 통과 문항을 개념(conceptIndex, null 포함)별로 점수 내림차순(동점·점수 없음은 생성 순)으로 세워 앞 M개만 남기고
// 나머지는 overflow(keep=false)로 표시한다 — 추가 LLM 호출 없음.
@Slf4j
@Component
public class FilterStage {

    static final String KIND = "filter";
    static final String SCHEMA_NAME = "quiz_filter";
    static final String MISSING_REASON = "판정 누락";
    static final int OUTPUT_TOKENS_PER_QUIZ = 200;
    static final int OUTPUT_TOKENS_BASE = 1024;
    static final int OUTPUT_TOKENS_CAP = 16384;

    private final LlmClient llmClient;
    private final LlmConcurrencyLimiter limiter;
    private final StagedJson json = new StagedJson();

    public FilterStage(LlmClient llmClient, LlmConcurrencyLimiter limiter) {
        this.llmClient = llmClient;
        this.limiter = limiter;
    }

    // call 은 호출을 생략했을 때 null
    public record Result(List<FilterVerdict> verdicts, LlmCallRecord call) {
        public Result {
            verdicts = List.copyOf(verdicts);
        }
    }

    public Result run(String document, List<Concept> concepts, List<GeneratedQuiz> quizzes, StagedPrompts prompts,
                      String modelId, int chunkIndex, Integer keepPerConcept) {
        if (quizzes.isEmpty()) {
            return new Result(List.of(), null);
        }
        String conceptLines = concepts.stream()
                .map(c -> "[%d] %s: %s".formatted(c.index(), c.name(), c.definition()))
                .collect(Collectors.joining("\n"));
        String userPrompt = PromptText.render(prompts.filterUser(), Map.of(
                "document", document, "concepts", conceptLines, "quizzes", quizBlock(quizzes)));
        int maxOutput = Math.min(OUTPUT_TOKENS_CAP, OUTPUT_TOKENS_BASE + OUTPUT_TOKENS_PER_QUIZ * quizzes.size());
        long start = System.nanoTime();
        String response = limiter.run(() -> llmClient.completeStructured(modelId, prompts.filterSystem(),
                userPrompt, SCHEMA_NAME, LlmSchemas.QUIZ_FILTER_SCHEMA, maxOutput));
        long durationMs = (System.nanoTime() - start) / 1_000_000;

        Map<Integer, FilterVerdict> byQuiz = new HashMap<>();
        for (FilterVerdict verdict : json.parseFilterVerdicts(response)) {
            if (verdict.quiz() < 1 || verdict.quiz() > quizzes.size()) {
                continue;
            }
            byQuiz.putIfAbsent(verdict.quiz(), verdict);
        }
        List<FilterVerdict> verdicts = new ArrayList<>(quizzes.size());
        for (int n = 1; n <= quizzes.size(); n++) {
            verdicts.add(byQuiz.getOrDefault(n, new FilterVerdict(n, true, MISSING_REASON, null)));
        }
        verdicts = applyKeepCap(verdicts, quizzes, keepPerConcept);
        LlmCallRecord call = new LlmCallRecord(KIND, chunkIndex, modelId, TokenEstimator.estimateTokens(userPrompt),
                TokenEstimator.estimateTokens(response), durationMs);
        log.info("단계 파이프라인 필터 [chunk={}, quizzes={}, kept={}, overflow={}, missing={}, model={}]", chunkIndex,
                quizzes.size(), verdicts.stream().filter(FilterVerdict::keep).count(),
                verdicts.stream().filter(FilterVerdict::overflow).count(), quizzes.size() - byQuiz.size(), modelId);
        return new Result(verdicts, call);
    }

    // 개념당 유지 상한 — 통과 문항을 conceptIndex 별로 모아 점수 내림차순(동점·null 은 번호순)으로 앞 M개만 keep, 나머지는 overflow
    static List<FilterVerdict> applyKeepCap(List<FilterVerdict> verdicts, List<GeneratedQuiz> quizzes,
                                            Integer keepPerConcept) {
        if (keepPerConcept == null) {
            return verdicts;
        }
        Map<Integer, List<FilterVerdict>> passedByConcept = new HashMap<>();
        for (FilterVerdict verdict : verdicts) {
            if (verdict.keep()) {
                Integer concept = quizzes.get(verdict.quiz() - 1).conceptIndex();
                passedByConcept.computeIfAbsent(concept, k -> new ArrayList<>()).add(verdict);
            }
        }
        Map<Integer, FilterVerdict> overflow = new HashMap<>();
        for (List<FilterVerdict> passed : passedByConcept.values()) {
            passed.sort(Comparator.comparingInt((FilterVerdict v) -> v.score() == null ? -1 : v.score()).reversed()
                    .thenComparingInt(FilterVerdict::quiz));
            for (int i = keepPerConcept; i < passed.size(); i++) {
                overflow.put(passed.get(i).quiz(), passed.get(i).asOverflow());
            }
        }
        List<FilterVerdict> capped = new ArrayList<>(verdicts.size());
        for (FilterVerdict verdict : verdicts) {
            capped.add(overflow.getOrDefault(verdict.quiz(), verdict));
        }
        return capped;
    }

    // "[문항 n]\n질문: …\n1. …\n2. …\n3. …\n4. …\n정답: …" 블록 — 보기 번호는 생성 응답 순서
    private static String quizBlock(List<GeneratedQuiz> quizzes) {
        StringBuilder block = new StringBuilder();
        for (int i = 0; i < quizzes.size(); i++) {
            GeneratedQuiz quiz = quizzes.get(i);
            block.append("[문항 ").append(i + 1).append("]\n질문: ").append(quiz.question()).append('\n');
            for (int c = 0; c < quiz.choices().size(); c++) {
                block.append(c + 1).append(". ").append(quiz.choices().get(c)).append('\n');
            }
            block.append("정답: ").append(quiz.answer()).append("\n\n");
        }
        return block.toString().strip();
    }
}
