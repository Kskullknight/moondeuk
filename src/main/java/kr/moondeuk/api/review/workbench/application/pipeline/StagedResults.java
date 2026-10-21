package kr.moondeuk.api.review.workbench.application.pipeline;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import kr.moondeuk.api.review.generation.application.dto.LlmCallRecord;
import kr.moondeuk.api.review.generation.application.sentence.SentenceChunking;
import kr.moondeuk.api.review.generation.application.sentence.SentenceChunking.SentenceChunk;
import kr.moondeuk.api.review.generation.application.staged.StagedModels;
import kr.moondeuk.api.review.generation.application.staged.StagedPrompts;
import kr.moondeuk.api.review.workbench.domain.PipelineResult;
import kr.moondeuk.api.review.workbench.domain.PipelineResult.GeneratedQuiz;
import kr.moondeuk.api.review.workbench.domain.PipelineResult.Group;
import kr.moondeuk.api.review.workbench.domain.Provenance;
import kr.moondeuk.api.review.generation.domain.staged.ChunkOutcome;
import kr.moondeuk.api.review.generation.domain.staged.ChunkOutcome.ChunkStatus;
import kr.moondeuk.api.review.generation.domain.staged.ChunkOutcome.Concept;
import kr.moondeuk.api.review.generation.domain.staged.ChunkOutcome.FilterVerdict;

// 슬롯 단계 파이프라인의 결과 조립 — 청크별 ChunkOutcome 을 개념 실험(ConceptResults)과 같은 PipelineResult·meta 계약으로 펼친다:
// 개념 번호는 청크를 가로질러 전역 1-base, "구간"(conceptGroups)은 문장 청크 하나, "조각"(fragments)도 문장 청크 하나(조각 = 구간).
// 제거 문항은 removedQuizzes 에 규칙 FILTER(필터 탈락)·OVERFLOW(유지 상한 초과)·EVIDENCE(근거 미매칭, DEV-652)로 넣어 UI 의 제거 패널·
// 잘못 제거 라벨이 그대로 동작한다. verify 메타는 규칙 판정기 요약과 같은 키(enabled·generated·kept·removedByRule·removedByOverflow·
// ruleCounts…)에 removedByEvidence 를 더한다 — judgeViolations 는 모델 탈락(removedByRule)만.
final class StagedResults {

    static final String RULE_FILTER = "FILTER";
    static final String RULE_OVERFLOW = "OVERFLOW";
    static final String RULE_EVIDENCE = "EVIDENCE";

    private StagedResults() {
    }

    static PipelineResult build(SentenceChunking chunking, List<ChunkOutcome> outcomes, StagedPrompts prompts,
                                StagedPrompts defaults, StagedModels models, Integer maxConcepts, int quizzesPerConcept,
                                Integer keepPerConcept) {
        Map<Integer, SentenceChunk> chunkByIndex = new HashMap<>();
        for (SentenceChunk chunk : chunking.chunks()) {
            chunkByIndex.put(chunk.index(), chunk);
        }

        // 전역 개념 번호 — (청크 번호, 청크 안 번호) → 전역 1-base. 청크 순·개념 순
        Map<Integer, Map<Integer, Integer>> globalIndex = new HashMap<>();
        List<Map<String, Object>> conceptMeta = new ArrayList<>();
        int next = 1;
        for (ChunkOutcome outcome : outcomes) {
            Map<Integer, Integer> local = new HashMap<>();
            for (Concept concept : outcome.concepts()) {
                local.put(concept.index(), next);
                Map<String, Object> entry = new LinkedHashMap<>();
                entry.put("index", next);
                entry.put("name", concept.name());
                entry.put("definition", concept.definition());
                entry.put("group", outcome.index());
                entry.put("fragments", List.of(outcome.index() - 1));
                entry.put("mergedFrom", List.of());
                entry.put("planned", quizzesPerConcept);
                conceptMeta.add(entry);
                next++;
            }
            globalIndex.put(outcome.index(), local);
        }

        List<GeneratedQuiz> quizzes = new ArrayList<>();
        List<Integer> scores = new ArrayList<>();
        List<Map<String, Object>> removed = new ArrayList<>();
        List<LlmCallRecord> steps = new ArrayList<>();
        List<Map<String, Object>> chunkMeta = new ArrayList<>();
        List<Map<String, Object>> chunkErrors = new ArrayList<>();
        Map<Integer, Integer> quizCountByConcept = new HashMap<>();
        Map<Integer, Integer> generatedByConcept = new HashMap<>();
        Map<Integer, Integer> removedByConcept = new HashMap<>();
        Map<Integer, Integer> negativeByConcept = new HashMap<>();
        List<Group> groups = new ArrayList<>();
        List<Map<String, Object>> groupMeta = new ArrayList<>();
        List<Map<String, Object>> fragmentMeta = new ArrayList<>();
        List<String> goals = new ArrayList<>();
        int generatedTotal = 0;
        int removedByRule = 0;
        int removedByOverflow = 0;
        int removedByEvidence = 0;

        for (ChunkOutcome outcome : outcomes) {
            SentenceChunk chunk = chunkByIndex.get(outcome.index());
            Provenance provenance = Provenance.scattered(chunk.sourceChunks());
            Map<Integer, Integer> local = globalIndex.getOrDefault(outcome.index(), Map.of());
            steps.addAll(outcome.calls());
            if (outcome.learningGoal() != null && !outcome.learningGoal().isBlank()) {
                goals.add(outcome.learningGoal());
            }
            int keptHere = 0;
            if (outcome.status() == ChunkStatus.COMPLETED) {
                for (int i = 0; i < outcome.generated().size(); i++) {
                    ChunkOutcome.GeneratedQuiz quiz = outcome.generated().get(i);
                    Integer concept = quiz.conceptIndex() == null ? null : local.get(quiz.conceptIndex());
                    generatedTotal++;
                    if (concept != null) {
                        generatedByConcept.merge(concept, 1, Integer::sum);
                    }
                    int quizNumber = i + 1;
                    FilterVerdict verdict = outcome.verdicts().stream().filter(v -> v.quiz() == quizNumber).findFirst()
                            .orElse(null);
                    boolean keep = verdict == null || verdict.keep();
                    if (!keep) {
                        String rule = ruleOf(verdict);
                        switch (rule) {
                            case RULE_OVERFLOW -> removedByOverflow++;
                            case RULE_EVIDENCE -> removedByEvidence++;
                            default -> removedByRule++;
                        }
                        if (concept != null) {
                            removedByConcept.merge(concept, 1, Integer::sum);
                        }
                        Map<String, Object> entry = new LinkedHashMap<>();
                        entry.put("question", quiz.question());
                        entry.put("answer", quiz.answer());
                        entry.put("choices", quiz.choices());
                        entry.put("conceptIndex", concept);
                        entry.put("group", outcome.index());
                        entry.put("score", verdict.score());
                        entry.put("violations", List.of(Map.of("rule", rule,
                                "source", "JUDGE", "reason", verdict.reason() == null ? "" : verdict.reason())));
                        removed.add(entry);
                        continue;
                    }
                    quizzes.add(new GeneratedQuiz(quiz.question(), quiz.answer(), quiz.choices(), provenance, concept));
                    scores.add(verdict == null ? null : verdict.score());
                    keptHere++;
                    if (concept != null) {
                        quizCountByConcept.merge(concept, 1, Integer::sum);
                        if (quiz.negative()) {
                            negativeByConcept.merge(concept, 1, Integer::sum);
                        }
                    }
                }
            } else if (outcome.status() == ChunkStatus.FAILED) {
                chunkErrors.add(Map.of("chunk", outcome.index(), "stage", String.valueOf(outcome.stage()),
                        "error", String.valueOf(outcome.error())));
            }

            List<Integer> conceptIndexes = outcome.concepts().stream().map(c -> local.get(c.index())).toList();
            groups.add(new Group(outcome.index(), provenance.chunkStart(), provenance.chunkEnd(), 0, null,
                    conceptIndexes.size() * quizzesPerConcept, keptHere, chunk.sourceChunks()));
            Map<String, Object> group = new LinkedHashMap<>();
            group.put("index", outcome.index());
            group.put("fragments", List.of(outcome.index() - 1));
            group.put("concepts", conceptIndexes);
            group.put("chars", chunk.chars());
            groupMeta.add(group);
            Map<String, Object> fragment = new LinkedHashMap<>();
            fragment.put("index", outcome.index() - 1);
            fragment.put("chunk", chunk.sourceChunks().isEmpty() ? 0 : chunk.sourceChunks().get(0));
            fragment.put("page", null);
            fragment.put("chars", chunk.chars());
            fragment.put("text", chunk.text());
            fragmentMeta.add(fragment);
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("index", outcome.index());
            entry.put("status", outcome.status().name());
            entry.put("stage", outcome.stage());
            entry.put("error", outcome.error());
            entry.put("chars", chunk.chars());
            entry.put("sourceChunks", chunk.sourceChunks());
            entry.put("concepts", conceptIndexes);
            entry.put("generated", outcome.generated().size());
            entry.put("kept", keptHere);
            entry.put("dropped", outcome.dropped());
            entry.put("durationMs", outcome.durationMs());
            chunkMeta.add(entry);
        }
        for (Map<String, Object> concept : conceptMeta) {
            int index = (Integer) concept.get("index");
            concept.put("quizCount", quizCountByConcept.getOrDefault(index, 0));
            concept.put("generatedCount", generatedByConcept.getOrDefault(index, 0));
            concept.put("removedCount", removedByConcept.getOrDefault(index, 0));
            concept.put("negativeCount", negativeByConcept.getOrDefault(index, 0));
        }

        Map<String, Object> verify = new LinkedHashMap<>();
        verify.put("enabled", true);
        verify.put("mode", "filter");
        verify.put("model", models.filter());
        verify.put("generated", generatedTotal);
        verify.put("kept", quizzes.size());
        verify.put("removedByRule", removedByRule);
        verify.put("removedByOverflow", removedByOverflow);
        verify.put("removedByEvidence", removedByEvidence);
        Map<String, Integer> ruleCounts = new LinkedHashMap<>();
        if (removedByRule > 0) {
            ruleCounts.put(RULE_FILTER, removedByRule);
        }
        if (removedByOverflow > 0) {
            ruleCounts.put(RULE_OVERFLOW, removedByOverflow);
        }
        if (removedByEvidence > 0) {
            ruleCounts.put(RULE_EVIDENCE, removedByEvidence);
        }
        verify.put("ruleCounts", ruleCounts);
        verify.put("codeViolations", 0);
        verify.put("judgeViolations", removedByRule);
        verify.put("keepPerConcept", keepPerConcept);

        Map<String, Object> meta = new LinkedHashMap<>(chunking.meta());
        meta.put("fragmentUnit", "sentence");
        meta.put("fragments", fragmentMeta);
        meta.put("conceptGroups", groupMeta);
        meta.put("concepts", conceptMeta);
        meta.put("conceptCount", conceptMeta.size());
        meta.put("learningGoal", String.join("\n", goals));
        meta.put("quizzesPerConcept", quizzesPerConcept);
        meta.put("maxConceptsPerChunk", maxConcepts);
        meta.put("keepPerConcept", keepPerConcept);
        meta.put("removedQuizzes", removed);
        meta.put("quizScores", scores);
        meta.put("verify", verify);
        meta.put("chunkOutcomes", chunkMeta);
        meta.put("chunkErrors", chunkErrors);
        meta.put("editedPrompts", editedPrompts(prompts, defaults));
        return new PipelineResult(quizzes, groups, steps, meta);
    }

    // 기본값과 다른 프롬프트 키 — 결과만 보고 어떤 프롬프트를 바꿨는지 알 수 있게
    private static List<String> editedPrompts(StagedPrompts prompts, StagedPrompts defaults) {
        List<String> edited = new ArrayList<>();
        if (!prompts.conceptSystem().equals(defaults.conceptSystem())) {
            edited.add("conceptSystem");
        }
        if (!prompts.conceptUser().equals(defaults.conceptUser())) {
            edited.add("conceptUser");
        }
        if (!prompts.generateSystem().equals(defaults.generateSystem())) {
            edited.add("generateSystem");
        }
        if (!prompts.generateUser().equals(defaults.generateUser())) {
            edited.add("generateUser");
        }
        if (!prompts.filterSystem().equals(defaults.filterSystem())) {
            edited.add("filterSystem");
        }
        if (!prompts.filterUser().equals(defaults.filterUser())) {
            edited.add("filterUser");
        }
        return edited;
    }

    // keep=false 판정의 제거 규칙 — 상한 초과·근거 미매칭이 아니면 모델 탈락
    private static String ruleOf(FilterVerdict verdict) {
        if (verdict.overflow()) {
            return RULE_OVERFLOW;
        }
        if (verdict.unmatched()) {
            return RULE_EVIDENCE;
        }
        return RULE_FILTER;
    }
}
