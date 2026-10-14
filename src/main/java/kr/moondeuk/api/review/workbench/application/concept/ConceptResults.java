package kr.moondeuk.api.review.workbench.application.concept;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import kr.moondeuk.api.review.generation.application.dto.LlmCallRecord;
import kr.moondeuk.api.review.workbench.application.concept.ConceptQuizGenerator.ConceptQuizResult;
import kr.moondeuk.api.review.workbench.application.concept.ConceptQuizGenerator.Generation;
import kr.moondeuk.api.review.workbench.domain.ConceptPlan;
import kr.moondeuk.api.review.workbench.domain.ConceptPlan.Concept;
import kr.moondeuk.api.review.workbench.domain.ConceptPlan.ConceptGroup;
import kr.moondeuk.api.review.workbench.domain.FragmentSplitter;
import kr.moondeuk.api.review.workbench.domain.FragmentSplitter.Fragment;
import kr.moondeuk.api.review.workbench.domain.PipelineResult;
import kr.moondeuk.api.review.workbench.domain.PipelineResult.GeneratedQuiz;
import kr.moondeuk.api.review.workbench.domain.PipelineResult.Group;
import kr.moondeuk.api.review.workbench.domain.Provenance;

// 개념 파이프라인 세 갈래의 공통 결과 조립 — 문항(conceptIndex·출처 청크), 그룹(기존 타임라인·positionDeciles 호환 투영),
// meta 공통 키(UI 계약: fragments·conceptGroups·concepts·linkErrors·coverage·answerDuplicates·overflowQuizzes·callOutcomes).
// 갈래 고유 관측값은 extraMeta 로 덧붙인다. 출처 청크: 개념이 정상 연결된 문항은 그 개념의 조각들, 아니면 호출 그룹의 조각들.
public final class ConceptResults {

    static final int PREVIEW_CHARS = 80;

    private ConceptResults() {
    }

    public static PipelineResult build(List<Fragment> fragments, ConceptPlan plan, Generation generation,
                                       List<LlmCallRecord> contextCalls, String learningGoal,
                                       FragmentSplitter.Unit unit, int quizzesPerConcept,
                                       Map<String, Object> extraMeta) {
        Map<Integer, Integer> quizCountByConcept = new HashMap<>();
        Map<Integer, Integer> quizCountByGroup = new HashMap<>();
        List<GeneratedQuiz> quizzes = new ArrayList<>();
        List<Map<String, Object>> linkErrors = new ArrayList<>();
        List<Integer> overflow = new ArrayList<>();
        List<Integer> negativeQuizzes = new ArrayList<>();
        Map<Integer, Integer> negativeByConcept = new HashMap<>();
        List<Integer> conceptIndexes = new ArrayList<>();
        List<String> answers = new ArrayList<>();
        for (int i = 0; i < generation.quizzes().size(); i++) {
            ConceptQuizResult result = generation.quizzes().get(i);
            boolean linked = result.linkError() == null;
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
        return new PipelineResult(quizzes, groups, steps, meta);
    }

    static String preview(String text) {
        String oneLine = text.replaceAll("\\s+", " ").strip();
        return oneLine.length() <= PREVIEW_CHARS ? oneLine : oneLine.substring(0, PREVIEW_CHARS) + "…";
    }
}
