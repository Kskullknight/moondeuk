package kr.moondeuk.api.review.workbench.application.concept;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Component;

import kr.moondeuk.api.review.generation.application.dto.LlmCallRecord;
import kr.moondeuk.api.review.workbench.application.concept.ConceptMerger.Merged;
import kr.moondeuk.api.review.workbench.application.concept.ConceptPromptProvider.CandidateConcept;
import kr.moondeuk.api.review.workbench.application.concept.GroupConceptExtractor.Extraction;
import kr.moondeuk.api.review.workbench.application.pipeline.PipelineContext;
import kr.moondeuk.api.review.generation.domain.sentence.FragmentSplitter.Fragment;
import kr.moondeuk.api.review.workbench.domain.PipelineResult;

// 임베딩 분할 갈래(클러스터링·시멘틱)의 공통 꼬리 — 구간(조각 묶음)이 정해진 뒤 구간별 개념 추출 → 전역 병합 → 담당 개념 생성
// (개념당 문항 × 과생성 배수) → 규칙 판정·제거 → 결과 조립. 두 갈래의 차이는 구간을 어떻게 나누느냐 하나뿐이어야 비교가 성립하므로 그 뒤는 여기서 같게 돈다.
@Component
public class GroupedConceptRunner {

    private final GroupConceptExtractor extractor;
    private final ConceptMerger merger;
    private final ConceptQuizGenerator quizGenerator;
    private final ConceptQuizVerifier verifier;

    public GroupedConceptRunner(GroupConceptExtractor extractor, ConceptMerger merger,
                                ConceptQuizGenerator quizGenerator, ConceptQuizVerifier verifier) {
        this.extractor = extractor;
        this.merger = merger;
        this.quizGenerator = quizGenerator;
        this.verifier = verifier;
    }

    // groupFragments: 구간마다 조각 인덱스(0-base) 목록, 구간 번호 = 위치 + 1. extraMeta: 갈래 고유 관측값
    public PipelineResult run(List<Fragment> fragments, List<List<Integer>> groupFragments, ConceptOptions options,
                              PipelineContext context, Map<String, Object> extraMeta) {
        String conceptModel = context.conceptModel();
        Extraction extraction = extractor.extractAll(fragments, groupFragments, conceptModel,
                options.maxConceptsPerGroup());
        Merged merged = merger.merge(extraction.candidates(), groupFragments, conceptModel);
        ConceptQuizGenerator.Generation generation = quizGenerator.generate(fragments, merged.plan(),
                options.generatedPerConcept(), context.generationModel(), options.quizPrompt());
        ConceptQuizVerifier.Verification verification = verifier.verify(merged.plan(), generation, options,
                context.verifyModel());

        List<LlmCallRecord> contextCalls = new ArrayList<>(extraction.calls());
        if (merged.call() != null) {
            contextCalls.add(merged.call());
        }
        Map<String, Object> meta = new LinkedHashMap<>();
        meta.put("conceptsBeforeMerge", extraction.candidates().stream().map(GroupedConceptRunner::candidateMeta).toList());
        meta.put("conceptCountBeforeMerge", extraction.candidates().size());
        meta.put("mergeGroups", merged.rawGroups());
        meta.put("mergeIgnoredMembers", merged.ignoredMembers());
        meta.put("groupGoals", extraction.goals());
        meta.putAll(extraMeta);
        String learningGoal = String.join("\n", extraction.goals().stream().filter(g -> !g.isBlank()).toList());
        return ConceptResults.build(fragments, merged.plan(), generation, verification, contextCalls, learningGoal,
                options.fragmentUnit(), options.quizzesPerConcept(), meta);
    }

    private static Map<String, Object> candidateMeta(CandidateConcept candidate) {
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("index", candidate.index());
        entry.put("name", candidate.name());
        entry.put("definition", candidate.definition());
        entry.put("group", candidate.group());
        return entry;
    }
}
