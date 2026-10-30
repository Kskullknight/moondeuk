package kr.moondeuk.api.review.workbench.application.concept;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import kr.moondeuk.api.review.generation.application.dto.LlmCallRecord;
import kr.moondeuk.api.review.workbench.application.concept.ConceptQuizGenerator.ConceptQuizResult;
import kr.moondeuk.api.review.workbench.application.concept.ConceptQuizGenerator.Generation;
import kr.moondeuk.api.review.workbench.application.concept.ConceptQuizVerifier.Verification;
import kr.moondeuk.api.review.workbench.application.concept.ConceptQuizVerifier.VerifyOutcome;
import kr.moondeuk.api.review.generation.domain.sentence.ConceptPlan;
import kr.moondeuk.api.review.generation.domain.sentence.ConceptPlan.Concept;
import kr.moondeuk.api.review.generation.domain.sentence.ConceptPlan.ConceptGroup;
import kr.moondeuk.api.review.generation.domain.sentence.FragmentSplitter;
import kr.moondeuk.api.review.generation.domain.sentence.FragmentSplitter.Fragment;
import kr.moondeuk.api.review.workbench.domain.PipelineResult;
import kr.moondeuk.api.review.workbench.domain.PipelineResult.GeneratedQuiz;
import kr.moondeuk.api.review.workbench.domain.PipelineResult.Group;
import kr.moondeuk.api.review.workbench.domain.Provenance;
import kr.moondeuk.api.review.workbench.domain.QuizRule;
import kr.moondeuk.api.review.workbench.domain.QuizSelection.Decision;
import kr.moondeuk.api.review.workbench.domain.Violation;
import kr.moondeuk.api.review.workbench.domain.Violation.Source;

// 개념 파이프라인 세 갈래의 공통 결과 조립 — 문항(conceptIndex·출처 청크), 그룹(기존 타임라인·positionDeciles 호환 투영),
// meta 공통 키(UI 계약: fragments·conceptGroups·concepts·linkErrors·coverage·answerDuplicates·overflowQuizzes·callOutcomes,
// 과생성·판정: generatedQuizCount·removedQuizzes·verify). 갈래 고유 관측값은 extraMeta 로 덧붙인다.
// 출처 청크: 개념이 정상 연결된 문항은 그 개념의 조각들, 아니면 호출 그룹의 조각들.
// 판정으로 제거된 문항은 quizzes 에서 빠지고(채점·지표·비용은 유지 문항 기준) meta.removedQuizzes 에 전문·사유로 남는다 —
// 기존 관측(커버리지·연결 오류·정답 중복·초과)은 유지 문항 기준이고, 제거 문항의 연결 오류는 그 항목의 linkError 에 있다.
public final class ConceptResults {

    static final int PREVIEW_CHARS = 80;

    private ConceptResults() {
    }

    public static PipelineResult build(List<Fragment> fragments, ConceptPlan plan, Generation generation,
                                       Verification verification, List<LlmCallRecord> contextCalls,
                                       String learningGoal, FragmentSplitter.Unit unit, int quizzesPerConcept,
                                       Map<String, Object> extraMeta) {
        if (verification.decisions().size() != generation.quizzes().size()) {
            throw new IllegalArgumentException("판정 결정 수가 생성 문항 수와 다름: " + verification.decisions().size()
                    + " vs " + generation.quizzes().size());
        }
        Map<Integer, Integer> quizCountByConcept = new HashMap<>();
        Map<Integer, Integer> generatedByConcept = new HashMap<>();
        Map<Integer, Integer> removedByConcept = new HashMap<>();
        Map<Integer, Integer> quizCountByGroup = new HashMap<>();
        List<GeneratedQuiz> quizzes = new ArrayList<>();
        List<Map<String, Object>> removed = new ArrayList<>();
        List<Map<String, Object>> linkErrors = new ArrayList<>();
        List<Integer> overflow = new ArrayList<>();
        List<Integer> negativeQuizzes = new ArrayList<>();
        Map<Integer, Integer> negativeByConcept = new HashMap<>();
        List<Integer> conceptIndexes = new ArrayList<>();
        List<String> answers = new ArrayList<>();
        for (int g = 0; g < generation.quizzes().size(); g++) {
            ConceptQuizResult result = generation.quizzes().get(g);
            boolean linked = result.linkError() == null;
            if (linked) {
                generatedByConcept.merge(result.conceptIndex(), 1, Integer::sum);
            }
            Decision decision = verification.decisions().get(g);
            if (decision.removed()) {
                removed.add(removedMeta(g, result, decision));
                if (linked) {
                    removedByConcept.merge(result.conceptIndex(), 1, Integer::sum);
                }
                continue;
            }
            // i: 유지 문항 목록 안의 인덱스 — linkErrors·overflowQuizzes·negativeQuizzes·채점이 이 인덱스를 쓴다
            int i = quizzes.size();
            List<Integer> sourceFragments = linked
                    ? plan.concept(result.conceptIndex()).fragments()
                    : plan.group(result.group()).fragments();
            Provenance provenance = Provenance.scattered(ConceptPlan.chunksOf(sourceFragments, fragments));
            quizzes.add(new GeneratedQuiz(result.quiz().question(), result.quiz().answer(), result.quiz().choices(),
                    provenance, linked ? result.conceptIndex() : null));
            conceptIndexes.add(linked ? result.conceptIndex() : null);
            answers.add(result.quiz().answer());
            quizCountByGroup.merge(result.group(), 1, Integer::sum);
            if (linked) {
                quizCountByConcept.merge(result.conceptIndex(), 1, Integer::sum);
            } else {
                linkErrors.add(Map.of("quiz", i, "reason", result.linkError().name(),
                        "conceptIndex", result.conceptIndex() == null ? -1 : result.conceptIndex(),
                        "group", result.group()));
            }
            if (result.overflow()) {
                overflow.add(i);
            }
            if (result.negative()) {
                negativeQuizzes.add(i);
                if (linked) {
                    negativeByConcept.merge(result.conceptIndex(), 1, Integer::sum);
                }
            }
        }

        List<Group> groups = new ArrayList<>();
        List<Map<String, Object>> groupMeta = new ArrayList<>();
        for (ConceptGroup group : plan.groups()) {
            List<Integer> chunks = ConceptPlan.chunksOf(group.fragments(), fragments);
            Provenance span = Provenance.scattered(chunks);
            int planned = group.concepts().size() * quizzesPerConcept;
            groups.add(new Group(group.index(), span.chunkStart(), span.chunkEnd(), 0, null, planned,
                    quizCountByGroup.getOrDefault(group.index(), 0), chunks));
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("index", group.index());
            entry.put("fragments", group.fragments());
            entry.put("concepts", group.concepts());
            entry.put("chars", group.fragments().stream().mapToInt(f -> fragments.get(f).chars()).sum());
            groupMeta.add(entry);
        }

        List<Map<String, Object>> conceptMeta = new ArrayList<>();
        for (Concept concept : plan.concepts()) {
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("index", concept.index());
            entry.put("name", concept.name());
            entry.put("definition", concept.definition());
            entry.put("group", concept.group());
            entry.put("fragments", concept.fragments());
            entry.put("mergedFrom", concept.mergedFrom());
            entry.put("planned", quizzesPerConcept);
            entry.put("quizCount", quizCountByConcept.getOrDefault(concept.index(), 0));
            entry.put("generatedCount", generatedByConcept.getOrDefault(concept.index(), 0));
            entry.put("removedCount", removedByConcept.getOrDefault(concept.index(), 0));
            entry.put("negativeCount", negativeByConcept.getOrDefault(concept.index(), 0));
            conceptMeta.add(entry);
        }

        List<Map<String, Object>> fragmentMeta = new ArrayList<>();
        for (Fragment fragment : fragments) {
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("index", fragment.index());
            entry.put("chunk", fragment.chunkIndex());
            entry.put("page", fragment.pageLabel());
            entry.put("chars", fragment.chars());
            entry.put("text", fragment.text());
            entry.put("preview", preview(fragment.text()));
            fragmentMeta.add(entry);
        }

        ConceptPlan.Coverage coverage = plan.coverage(conceptIndexes);
        Map<String, Object> meta = new LinkedHashMap<>();
        meta.put("fragmentUnit", unit.name().toLowerCase());
        meta.put("fragmentCount", fragments.size());
        meta.put("quizzesPerConcept", quizzesPerConcept);
        meta.put("learningGoal", learningGoal == null ? "" : learningGoal);
        meta.put("conceptCount", plan.concepts().size());
        meta.put("concepts", conceptMeta);
        meta.put("conceptGroups", groupMeta);
        meta.put("fragments", fragmentMeta);
        meta.put("coverage", Map.of("withQuiz", coverage.withQuiz(), "without", coverage.without()));
        meta.put("linkErrors", linkErrors);
        meta.put("overflowQuizzes", overflow);
        // 부정형 문항(v5 규칙: 학습 항목당 1문항) — 인덱스 목록과 2개 이상인 개념
        meta.put("negativeQuizzes", negativeQuizzes);
        meta.put("negativeOverConcepts", negativeByConcept.entrySet().stream()
                .filter(e -> e.getValue() > 1).map(Map.Entry::getKey).sorted().toList());
        meta.put("answerDuplicates", ConceptPlan.answerDuplicates(answers));
        meta.put("generatedQuizCount", generation.quizzes().size());
        meta.put("removedQuizzes", removed);
        meta.put("verify", verifyMeta(verification, generation.quizzes().size(), quizzes.size()));
        meta.put("callOutcomes", generation.outcomes().stream().map(o -> {
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("group", o.group());
            entry.put("concepts", o.concepts());
            entry.put("returned", o.returned());
            entry.put("dropped", o.dropped());
            entry.put("error", o.error());
            return entry;
        }).toList());
        meta.putAll(extraMeta);

        List<LlmCallRecord> steps = new ArrayList<>(contextCalls);
        steps.addAll(generation.calls());
        steps.addAll(verification.calls());
        return new PipelineResult(quizzes, groups, steps, meta);
    }

    // 제거 문항 — 생성 순서 인덱스·전문·연결·사유. UI 가 개념 행 아래에 회색으로 그리고 "잘못 제거" 라벨을 r<index> 키로 붙인다
    private static Map<String, Object> removedMeta(int generatedIndex, ConceptQuizResult result, Decision decision) {
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("index", generatedIndex);
        entry.put("question", result.quiz().question());
        entry.put("answer", result.quiz().answer());
        entry.put("choices", result.quiz().choices());
        entry.put("conceptIndex", result.linkError() == null ? result.conceptIndex() : null);
        entry.put("linkError", result.linkError() == null ? null : result.linkError().name());
        entry.put("group", result.group());
        entry.put("negative", result.negative());
        entry.put("overflow", decision.overflow());
        entry.put("violations", decision.violations().stream().map(ConceptResults::violationMeta).toList());
        return entry;
    }

    private static Map<String, Object> violationMeta(Violation violation) {
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("rule", violation.rule().name());
        entry.put("source", violation.source().name());
        entry.put("reason", violation.reason());
        return entry;
    }

    // 판정 집계 — ruleCounts 는 제거 문항 수를 규칙별로(한 문항이 같은 규칙을 코드·판정 양쪽에서 어겨도 1, OVERFLOW 는
    // removedByOverflow 로 따로), codeViolations·judgeViolations 는 위반 건수, calls 는 호출별 관측
    private static Map<String, Object> verifyMeta(Verification verification, int generated, int kept) {
        Map<String, Integer> ruleCounts = new LinkedHashMap<>();
        int codeViolations = 0;
        int judgeViolations = 0;
        for (Decision decision : verification.decisions()) {
            if (!decision.removed()) {
                continue;
            }
            java.util.Set<QuizRule> counted = java.util.EnumSet.noneOf(QuizRule.class);
            for (Violation violation : decision.violations()) {
                if (violation.rule() == QuizRule.OVERFLOW) {
                    continue;
                }
                if (counted.add(violation.rule())) {
                    ruleCounts.merge(violation.rule().name(), 1, Integer::sum);
                }
                if (violation.source() == Source.CODE) {
                    codeViolations++;
                } else {
                    judgeViolations++;
                }
            }
        }
        Map<String, Object> meta = new LinkedHashMap<>();
        meta.put("enabled", verification.enabled());
        meta.put("overgenerate", verification.overgenerate());
        meta.put("model", verification.modelId());
        meta.put("generated", generated);
        meta.put("kept", kept);
        meta.put("removedByRule", (int) verification.removedByRule());
        meta.put("removedByOverflow", (int) verification.removedByOverflow());
        meta.put("ruleCounts", ruleCounts);
        meta.put("codeViolations", codeViolations);
        meta.put("judgeViolations", judgeViolations);
        meta.put("calls", verification.outcomes().stream().map(ConceptResults::outcomeMeta).toList());
        return meta;
    }

    private static Map<String, Object> outcomeMeta(VerifyOutcome outcome) {
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("call", outcome.call());
        entry.put("group", outcome.group());
        entry.put("concepts", outcome.concepts());
        entry.put("quizzes", outcome.quizzes());
        entry.put("verdicts", outcome.verdicts());
        entry.put("error", outcome.error());
        return entry;
    }

    static String preview(String text) {
        String oneLine = text.replaceAll("\\s+", " ").strip();
        return oneLine.length() <= PREVIEW_CHARS ? oneLine : oneLine.substring(0, PREVIEW_CHARS) + "…";
    }
}
