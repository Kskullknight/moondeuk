package kr.moondeuk.api.review.generation.application.staged;

import java.util.ArrayList;
import java.util.List;

import org.springframework.stereotype.Component;

import kr.moondeuk.api.review.generation.application.dto.LlmCallRecord;
import kr.moondeuk.api.review.generation.domain.sentence.FragmentSplitter.Fragment;
import kr.moondeuk.api.review.generation.domain.staged.ChunkOutcome;
import kr.moondeuk.api.review.generation.domain.staged.ChunkOutcome.ChunkStatus;
import kr.moondeuk.api.review.generation.domain.staged.ChunkOutcome.Concept;
import kr.moondeuk.api.review.generation.domain.staged.ChunkOutcome.FilterVerdict;
import kr.moondeuk.api.review.generation.domain.staged.ChunkOutcome.GeneratedQuiz;
import kr.moondeuk.api.review.generation.domain.staged.EvidenceLocator;
import lombok.extern.slf4j.Slf4j;

// 청크 하나의 개념 → 생성 → 필터 — 단계 파이프라인 실행(StagedRunService)과 워크벤치 슬롯(StagedPipeline)이 같은 꼬리를 쓴다.
// 생성 직후 문항마다 근거 원문(evidence)을 청크 문장에서 찾아 쪽수를 붙인다(EvidenceLocator, LLM 호출 없음).
// 어느 단계에서 실패해도 그때까지의 산출물·호출 기록을 남기고 그 청크만 FAILED(stage·error). 개념 0개는 SKIPPED(생성·필터 호출 없음).
@Slf4j
@Component
public class StagedChunkRunner {

    static final String STAGE_CONCEPT = "concept";
    static final String STAGE_GENERATE = "generate";
    static final String STAGE_FILTER = "filter";

    private final ConceptStage conceptStage;
    private final GenerateStage generateStage;
    private final FilterStage filterStage;

    public StagedChunkRunner(ConceptStage conceptStage, GenerateStage generateStage, FilterStage filterStage) {
        this.conceptStage = conceptStage;
        this.generateStage = generateStage;
        this.filterStage = filterStage;
    }

    // models.transcribe 는 쓰지 않는다. keepPerConcept 가 null 이면 필터 통과분 전부 유지. sentences 는 이 청크를 이룬 문장(쪽수 라벨 포함)
    public ChunkOutcome run(int index, String text, List<Fragment> sentences, StagedPrompts prompts,
                            StagedModels models, int maxConcepts, int quizzesPerConcept, Integer keepPerConcept) {
        long start = System.nanoTime();
        List<LlmCallRecord> calls = new ArrayList<>();
        String stage = STAGE_CONCEPT;
        String title = null;
        String learningGoal = null;
        List<Concept> concepts = List.of();
        List<GeneratedQuiz> generated = List.of();
        int dropped = 0;
        List<FilterVerdict> verdicts = List.of();
        try {
            ConceptStage.Result concept = conceptStage.run(text, prompts, models.concept(), maxConcepts, index);
            calls.add(concept.call());
            title = concept.title();
            learningGoal = concept.learningGoal();
            concepts = concept.concepts();
            if (concepts.isEmpty()) {
                return new ChunkOutcome(index, ChunkStatus.SKIPPED, null, null, title, learningGoal, concepts, generated,
                        dropped, verdicts, calls, elapsed(start));
            }

            stage = STAGE_GENERATE;
            GenerateStage.Result generation = generateStage.run(text, concepts, prompts, models.generate(),
                    quizzesPerConcept, index);
            calls.add(generation.call());
            generated = generation.quizzes().stream()
                    .map(quiz -> quiz.located(EvidenceLocator.locate(quiz.evidence(), sentences)))
                    .toList();
            dropped = generation.dropped();

            stage = STAGE_FILTER;
            FilterStage.Result filter = filterStage.run(text, concepts, generated, prompts, models.filter(), index,
                    keepPerConcept);
            if (filter.call() != null) {
                calls.add(filter.call());
            }
            verdicts = filter.verdicts();
            return new ChunkOutcome(index, ChunkStatus.COMPLETED, null, null, title, learningGoal, concepts, generated,
                    dropped, verdicts, calls, elapsed(start));
        } catch (Exception e) {
            log.warn("단계 파이프라인 청크 실패 [chunk={}, stage={}]", index, stage, e);
            return new ChunkOutcome(index, ChunkStatus.FAILED, stage, describe(e), title, learningGoal, concepts, generated,
                    dropped, verdicts, calls, elapsed(start));
        }
    }

    static String describe(Throwable e) {
        return e.getClass().getSimpleName() + (e.getMessage() == null ? "" : ": " + e.getMessage());
    }

    private static long elapsed(long startNanos) {
        return (System.nanoTime() - startNanos) / 1_000_000;
    }
}
