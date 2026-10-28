package kr.moondeuk.api.review.generation.application.staged;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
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
// 통과 문항 중 근거를 청크 원문에서 못 찾은 문항(evidenceMatched=false)은 채택 전에 unmatched(keep=false)로 뺀다 — 상한 유무와 무관
// (DEV-652: 채택 뒤에 빼면 근거 맞는 차순위가 이미 overflow 로 버려져 개념이 0개가 된다).
// keepPerConcept 가 있으면 남은 통과 문항을 개념(conceptIndex, null 포함)별로 점수 내림차순 → 근거 매칭 → 생성 순으로 세워 앞 M개만
// 남기고 나머지는 overflow(keep=false)로 표시한다. 통과 후보가 0개인 개념은 비어 있는 채로 둔다 — 추가 LLM 호출 없음.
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
        return run(document, concepts, quizzes, prompts, modelId, chunkIndex, keepPerConcept, Set.of(), Map.of());
    }

    // excludedRules·ruleOverrides 는 트랙별 규칙표 조정(DEV-630, FilterRules) — 비어 있으면 요청 필터 프롬프트 그대로
    public Result run(String document, List<Concept> concepts, List<GeneratedQuiz> quizzes, StagedPrompts prompts,
                      String modelId, int chunkIndex, Integer keepPerConcept, Set<String> excludedRules,
                      Map<String, String> ruleOverrides) {
        if (quizzes.isEmpty()) {
            return new Result(List.of(), null);
        }
        String conceptLines = concepts.stream()
                .map(c -> "[%d] %s: %s".formatted(c.index(), c.name(), c.definition()))
                .collect(Collectors.joining("\n"));
        String template = FilterRules.apply(prompts.filterUser(), excludedRules, ruleOverrides);
        String userPrompt = PromptText.render(template, Map.of(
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
        verdicts = applyKeepCap(excludeUnmatched(verdicts, quizzes), quizzes, keepPerConcept);
        LlmCallRecord call = new LlmCallRecord(KIND, chunkIndex, modelId, TokenEstimator.estimateTokens(userPrompt),
                TokenEstimator.estimateTokens(response), durationMs);
        log.info("단계 파이프라인 필터 [chunk={}, quizzes={}, kept={}, unmatched={}, overflow={}, missing={}, model={}]",
                chunkIndex, quizzes.size(), verdicts.stream().filter(FilterVerdict::keep).count(),
                verdicts.stream().filter(FilterVerdict::unmatched).count(),
                verdicts.stream().filter(FilterVerdict::overflow).count(), quizzes.size() - byQuiz.size(), modelId);
        String rejections = rejectionSummary(verdicts);
        if (!rejections.isEmpty()) {
            log.info("단계 파이프라인 필터 탈락 사유 [chunk={}, {}]", chunkIndex, rejections);
        }
        return new Result(verdicts, call);
    }

    // 근거 미매칭 제외 — 통과 문항 중 evidenceMatched=false 를 unmatched 로 내린다. 모델이 이미 떨어뜨린 문항은 그대로(필터 탈락)
    static List<FilterVerdict> excludeUnmatched(List<FilterVerdict> verdicts, List<GeneratedQuiz> quizzes) {
        List<FilterVerdict> excluded = new ArrayList<>(verdicts.size());
        for (FilterVerdict verdict : verdicts) {
            boolean matched = quizzes.get(verdict.quiz() - 1).evidenceMatched();
            excluded.add(verdict.keep() && !matched ? verdict.asUnmatched() : verdict);
        }
        return excluded;
    }

    // 탈락 사유 집계 — 모델 탈락은 reason 머리의 규칙 ID("A1: …", "Q3, A5: …")로 세고, ID 가 없으면 기타. 미매칭·상한 초과는 따로.
    // 로그로만 쓴다(어느 규칙이 문항을 깎는지 운영에서 보기 위해). 탈락이 없으면 빈 문자열.
    private static final Pattern REASON_RULE_IDS = Pattern.compile("^\\s*([A-Z][0-9]+(?:\\s*,\\s*[A-Z][0-9]+)*)");

    static String rejectionSummary(List<FilterVerdict> verdicts) {
        Map<String, Integer> byRule = new LinkedHashMap<>();
        int other = 0, unmatched = 0, overflow = 0;
        for (FilterVerdict verdict : verdicts) {
            if (verdict.unmatched()) {
                unmatched++;
            } else if (verdict.overflow()) {
                overflow++;
            } else if (!verdict.keep()) {
                Matcher matcher = REASON_RULE_IDS.matcher(verdict.reason() == null ? "" : verdict.reason());
                if (matcher.find()) {
                    for (String id : matcher.group(1).split("\\s*,\\s*")) {
                        byRule.merge(id, 1, Integer::sum);
                    }
                } else {
                    other++;
                }
            }
        }
        List<String> parts = new ArrayList<>();
        byRule.forEach((id, count) -> parts.add(id + "=" + count));
        if (other > 0) {
            parts.add("기타=" + other);
        }
        if (unmatched > 0) {
            parts.add("unmatched=" + unmatched);
        }
        if (overflow > 0) {
            parts.add("overflow=" + overflow);
        }
        return String.join(", ", parts);
    }

    // 개념당 유지 상한 — 개념(conceptIndex)마다 후보를 ① 통과(근거 일치) ② 규칙 위반(근거 일치) ③ 근거 미매칭 순, 같은 단계 안에서는
    // 점수 내림차순 → 번호순으로 세워 앞 M개를 keep 한다. 통과 문항이 M개 이상이면 ②③은 쓰이지 않는다(기존 동작). 모자랄 때만
    // ②③에서 채우고 사유에 "보충(…)" 을 붙인다 — 규칙 위반으로 개념이 통째로 비는 것보다 점수 상위 문항을 남기는 쪽이 낫다는 결정(2026-10-27).
    // 통과 문항 중 M개를 넘는 것은 overflow. 상한이 없으면 통과 문항만 전부 keep(채움 없음).
    static final String FILL_RULE_PREFIX = "보충(규칙 위반): ";
    static final String FILL_UNMATCHED_PREFIX = "보충(근거 미매칭): ";

    static List<FilterVerdict> applyKeepCap(List<FilterVerdict> verdicts, List<GeneratedQuiz> quizzes,
                                            Integer keepPerConcept) {
        if (keepPerConcept == null) {
            return verdicts;
        }
        Map<Integer, List<FilterVerdict>> byConcept = new HashMap<>();
        for (FilterVerdict verdict : verdicts) {
            Integer concept = quizzes.get(verdict.quiz() - 1).conceptIndex();
            byConcept.computeIfAbsent(concept, k -> new ArrayList<>()).add(verdict);
        }
        Comparator<FilterVerdict> byScore = Comparator
                .comparingInt((FilterVerdict v) -> v.score() == null ? -1 : v.score()).reversed()
                .thenComparingInt(FilterVerdict::quiz);
        Map<Integer, FilterVerdict> replaced = new HashMap<>();
        for (List<FilterVerdict> group : byConcept.values()) {
            List<FilterVerdict> passed = group.stream().filter(v -> v.keep() && !v.unmatched()).sorted(byScore)
                    .toList();
            for (int i = keepPerConcept; i < passed.size(); i++) {
                replaced.put(passed.get(i).quiz(), passed.get(i).asOverflow());
            }
            int shortfall = keepPerConcept - Math.min(passed.size(), keepPerConcept);
            if (shortfall == 0) {
                continue;
            }
            List<FilterVerdict> violated = group.stream().filter(v -> !v.keep() && !v.unmatched()).sorted(byScore)
                    .toList();
            for (FilterVerdict v : violated) {
                if (shortfall == 0) {
                    break;
                }
                replaced.put(v.quiz(), new FilterVerdict(v.quiz(), true, FILL_RULE_PREFIX + v.reason(), v.score(),
                        false, false));
                shortfall--;
            }
            List<FilterVerdict> unmatched = group.stream().filter(FilterVerdict::unmatched).sorted(byScore).toList();
            for (FilterVerdict v : unmatched) {
                if (shortfall == 0) {
                    break;
                }
                replaced.put(v.quiz(), new FilterVerdict(v.quiz(), true, FILL_UNMATCHED_PREFIX + v.reason(),
                        v.score(), false, true));
                shortfall--;
            }
        }
        List<FilterVerdict> capped = new ArrayList<>(verdicts.size());
        for (FilterVerdict verdict : verdicts) {
            capped.add(replaced.getOrDefault(verdict.quiz(), verdict));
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
