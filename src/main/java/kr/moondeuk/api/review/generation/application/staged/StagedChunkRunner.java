package kr.moondeuk.api.review.generation.application.staged;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.DoubleAdder;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import kr.moondeuk.api.review.generation.application.dto.LlmCallRecord;
import kr.moondeuk.api.review.generation.domain.sentence.FragmentSplitter.Fragment;
import kr.moondeuk.api.review.generation.domain.staged.ChunkOutcome;
import kr.moondeuk.api.review.generation.domain.staged.ChunkOutcome.ChunkStatus;
import kr.moondeuk.api.review.generation.domain.staged.ChunkOutcome.Concept;
import kr.moondeuk.api.review.generation.domain.staged.ChunkOutcome.FilterVerdict;
import kr.moondeuk.api.review.generation.domain.staged.ChunkOutcome.GeneratedQuiz;
import kr.moondeuk.api.review.generation.domain.staged.EvidenceLocator;
import kr.moondeuk.api.review.generation.domain.staged.VocabEntry;
import kr.moondeuk.api.review.generation.domain.staged.VocabParser;
import kr.moondeuk.api.review.topic.domain.KnowledgeType;
import lombok.extern.slf4j.Slf4j;

// 청크 하나의 개념 → 생성 → 필터 — 단계 파이프라인 실행(StagedRunService)과 워크벤치 슬롯(StagedPipeline)이 같은 꼬리를 쓴다.
// 생성 직후 문항마다 근거 원문(evidence)을 청크 문장에서 찾아 쪽수를 붙인다(EvidenceLocator, LLM 호출 없음).
// 생성·필터는 개념 GENERATE_BATCH_CONCEPTS 개 묶음마다 병렬로 돈다(runBatches).
// 어느 단계에서 실패해도 그때까지의 산출물·호출 기록을 남기고 그 청크만 FAILED(stage·error). 개념 0개는 SKIPPED(생성·필터 호출 없음).
// routing 이 있으면 맨 앞에 route(지식 유형 분류, DEV-630)를 돌려 그 트랙 묶음으로 개념·생성 프롬프트와 필터 규칙표를 바꾼다.
// route 는 실패해도 PROCESS(현행 프롬프트)로 폴백하므로 청크를 실패시키지 않는다. routing 이 null 이면 현행 그대로.
// route 가 VOCAB(단어장, DEV-658)이면 개념·생성·필터 대신 단어·뜻 파싱만 하고 문항은 파일 단위(VocabQuizAssembler)로 미룬다.
@Slf4j
@Component
public class StagedChunkRunner {

    static final String STAGE_ROUTE = "route";
    static final String STAGE_CONCEPT = "concept";
    static final String STAGE_GENERATE = "generate";
    static final String STAGE_FILTER = "filter";
    public static final int GENERATE_BATCH_CONCEPTS = 10;
    // 진행률 스텝 수 — 개념·생성·필터 (DEV-655)
    private static final int STEPS = 3;
    // VOCAB 청크에서 코드 파싱 항목이 이보다 적으면 형식을 못 읽은 것으로 보고 개념 단계(LLM)로 단어·뜻 쌍을 뽑는다(DEV-658)
    public static final int VOCAB_MIN_PARSED = 5;

    private final ConceptStage conceptStage;
    private final GenerateStage generateStage;
    private final FilterStage filterStage;
    private final RouteStage routeStage;
    private final Executor executor;
    // 필터 뒤 문항이 하나도 안 남은 개념만 모아 한 번 더 생성 → 필터를 돌려 채운다(한 묶음당 1회). 운영 기본 켜짐,
    // 테스트 프로퍼티는 꺼서 기존 호출 수 단언을 유지한다. 실측(세계사 PDF, 2026-10-27): 개념 62개 중 21개가 필터 탈락만으로 비었다
    private final boolean refillEmptyConcepts;

    // 테스트용 — 묶음을 호출 스레드에서 차례로 돈다, 빈 개념 다시 채우기 없음
    public StagedChunkRunner(ConceptStage conceptStage, GenerateStage generateStage, FilterStage filterStage,
                             RouteStage routeStage) {
        this(conceptStage, generateStage, filterStage, routeStage, Runnable::run, false);
    }

    // 테스트용 — 실행기만 바꾼다, 빈 개념 다시 채우기 없음
    public StagedChunkRunner(ConceptStage conceptStage, GenerateStage generateStage, FilterStage filterStage,
                             RouteStage routeStage, Executor executor) {
        this(conceptStage, generateStage, filterStage, routeStage, executor, false);
    }

    @Autowired
    public StagedChunkRunner(ConceptStage conceptStage, GenerateStage generateStage, FilterStage filterStage,
                             RouteStage routeStage, @Qualifier("virtualTaskExecutor") Executor executor,
                             @Value("${app.review.generation.staged.refill-empty-concepts:true}")
                             boolean refillEmptyConcepts) {
        this.conceptStage = conceptStage;
        this.generateStage = generateStage;
        this.filterStage = filterStage;
        this.routeStage = routeStage;
        this.executor = executor;
        this.refillEmptyConcepts = refillEmptyConcepts;
    }

    // models.transcribe 는 쓰지 않는다. keepPerConcept 가 null 이면 필터 통과분 전부 유지. sentences 는 이 청크를 이룬 문장(쪽수 라벨 포함)
    public ChunkOutcome run(int index, String text, List<Fragment> sentences, StagedPrompts prompts,
                            StagedModels models, Integer maxConcepts, int quizzesPerConcept, Integer keepPerConcept) {
        return run(index, text, sentences, prompts, models, maxConcepts, quizzesPerConcept, keepPerConcept, null);
    }

    public ChunkOutcome run(int index, String text, List<Fragment> sentences, StagedPrompts prompts,
                            StagedModels models, Integer maxConcepts, int quizzesPerConcept, Integer keepPerConcept,
                            TrackRouting routing) {
        return run(index, text, sentences, prompts, models, maxConcepts, quizzesPerConcept, keepPerConcept, routing,
                StagedProgress.NONE);
    }

    // 진행률(DEV-655) — 개념이 끝나면 1스텝, 생성·필터는 묶음마다 1/묶음 수 스텝씩. SKIPPED·FAILED 는 남은 스텝을 finally 에서 한꺼번에 알린다
    public ChunkOutcome run(int index, String text, List<Fragment> sentences, StagedPrompts prompts,
                            StagedModels models, Integer maxConcepts, int quizzesPerConcept, Integer keepPerConcept,
                            TrackRouting routing, StagedProgress progress) {
        long start = System.nanoTime();
        DoubleAdder stepsReported = new DoubleAdder();
        List<LlmCallRecord> calls = new ArrayList<>();
        KnowledgeType knowledgeType = null;
        String routeReason = null;
        Set<String> excludedRules = Set.of();
        Map<String, String> ruleOverrides = Map.of();
        if (routing != null) {
            RouteStage.Result route = routeStage.run(text, routing.routeSystem(), routing.routeUser(), models.route(),
                    index);
            calls.addAll(route.calls());
            knowledgeType = route.knowledgeType();
            routeReason = route.reason();
            KnowledgeTrackPrompts track = routing.tracks().apply(knowledgeType);
            prompts = track.applyTo(prompts);
            excludedRules = track.excludedFilterRules();
            ruleOverrides = track.filterRuleOverrides();
        }
        if (knowledgeType == KnowledgeType.VOCAB) {
            // 진행률(DEV-655) — 단어장 청크는 개념·생성·필터를 돌지 않으므로 끝날 때 청크 몫 3스텝을 한꺼번에 알린다
            try {
                return runVocab(index, text, sentences, prompts, models, calls, routeReason, start);
            } finally {
                progress.stepsDone(STEPS);
            }
        }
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
                        dropped, verdicts, calls, elapsed(start), knowledgeType, routeReason);
            }
            progress.stepsDone(1);
            stepsReported.add(1);

            stage = STAGE_GENERATE;
            // 생성·필터 2스텝을 묶음 수로 나눠 묶음마다 알린다 — 묶음이 병렬이라 끝나는 대로 오른다
            int batchCount = (concepts.size() + GENERATE_BATCH_CONCEPTS - 1) / GENERATE_BATCH_CONCEPTS;
            Runnable batchStep = () -> {
                progress.stepsDone(1.0 / batchCount);
                stepsReported.add(1.0 / batchCount);
            };
            List<BatchResult> batches = runBatches(text, sentences, concepts, prompts, models, quizzesPerConcept,
                    keepPerConcept, excludedRules, ruleOverrides, index, batchStep);
            List<GeneratedQuiz> allGenerated = new ArrayList<>();
            List<FilterVerdict> allVerdicts = new ArrayList<>();
            BatchFailure failure = null;
            for (BatchResult batch : batches) {
                calls.addAll(batch.calls());
                allGenerated.addAll(batch.generated());
                dropped += batch.dropped();
                if (batch.failure() != null) {
                    failure = failure == null ? batch.failure() : failure;
                    continue;
                }
                for (FilterVerdict verdict : batch.verdicts()) {
                    allVerdicts.add(renumber(verdict, allGenerated.size() - batch.generated().size()));
                }
            }
            generated = List.copyOf(allGenerated);
            if (failure != null) {
                stage = failure.stage();
                throw failure.cause();
            }
            // 개념 번호는 묶음끼리 겹치지 않아 묶음별 유지 상한이 곧 청크 상한이지만, 번호 없는(null) 문항은 묶음마다 따로 세였다 —
            // 합친 판정에 상한을 한 번 더 건다(실제 개념 묶음은 이미 상한 안이라 그대로)
            verdicts = List.copyOf(FilterStage.applyKeepCap(allVerdicts, generated, keepPerConcept));
            return new ChunkOutcome(index, ChunkStatus.COMPLETED, null, null, title, learningGoal, concepts, generated,
                    dropped, verdicts, calls, elapsed(start), knowledgeType, routeReason);
        } catch (Exception e) {
            log.warn("단계 파이프라인 청크 실패 [chunk={}, stage={}]", index, stage, e);
            return new ChunkOutcome(index, ChunkStatus.FAILED, stage, describe(e), title, learningGoal, concepts, generated,
                    dropped, verdicts, calls, elapsed(start), knowledgeType, routeReason);
        } finally {
            progress.stepsDone(Math.max(0, STEPS - stepsReported.sum()));
        }
    }

    /** 개념이 정해진 생성 → 필터 결과(DEV-634 재생성) — kept 는 필터 통과·상한 안 문항(생성 순서), calls 는 LLM 호출 기록. */
    public record GenerateFilterResult(List<GeneratedQuiz> kept, List<LlmCallRecord> calls) {
        public GenerateFilterResult {
            kept = List.copyOf(kept);
            calls = List.copyOf(calls);
        }
    }

    // 개념 단계 없이 주어진 개념으로 생성 → 필터만 돈다(DEV-634 재생성 — 개념은 주제에 이미 저장돼 있다). 묶음 나누기·근거 위치·
    // 번호 되돌리기·유지 상한은 run 과 같은 runBatches 를 쓴다. 묶음 하나라도 실패하면 그 원인 예외를 그대로 던진다 — 호출 측
    // (QuizGenerationFailureCode.from)이 원인 타입으로 실패 코드를 고른다. kept 는 ChunkOutcome.kept() 와 같은 규칙(판정 없으면 유지)
    public GenerateFilterResult generateAndFilter(String text, List<Fragment> sentences, List<Concept> concepts,
                                                  StagedPrompts prompts, StagedModels models, int quizzesPerConcept,
                                                  Integer keepPerConcept, Set<String> excludedRules,
                                                  Map<String, String> ruleOverrides, int index) {
        if (concepts.isEmpty()) {
            return new GenerateFilterResult(List.of(), List.of());
        }
        List<BatchResult> batches = runBatches(text, sentences, concepts, prompts, models, quizzesPerConcept,
                keepPerConcept, excludedRules, ruleOverrides, index, () -> { });
        List<LlmCallRecord> calls = new ArrayList<>();
        List<GeneratedQuiz> generated = new ArrayList<>();
        List<FilterVerdict> verdicts = new ArrayList<>();
        for (BatchResult batch : batches) {
            if (batch.failure() != null) {
                throw rethrowable(batch.failure().cause());
            }
            int offset = generated.size();
            calls.addAll(batch.calls());
            generated.addAll(batch.generated());
            for (FilterVerdict verdict : batch.verdicts()) {
                verdicts.add(renumber(verdict, offset));
            }
        }
        List<FilterVerdict> capped = FilterStage.applyKeepCap(verdicts, generated, keepPerConcept);
        List<GeneratedQuiz> kept = new ChunkOutcome(index, ChunkStatus.COMPLETED, null, null, null, null, concepts,
                generated, 0, capped, calls, 0L).kept();
        return new GenerateFilterResult(kept, calls);
    }

    private static RuntimeException rethrowable(Exception cause) {
        return cause instanceof RuntimeException runtime ? runtime : new IllegalStateException(describe(cause), cause);
    }

    // 단어장 청크(DEV-658) — 개념·생성·필터를 돌지 않고 단어·뜻을 코드로 파싱해 vocab 에 담는다(근거 행마다 쪽수). 문항은 파일 단위로
    // VocabQuizAssembler 가 만든다. 파싱 항목이 VOCAB_MIN_PARSED 개 미만이면 VOCAB 개념 프롬프트로 "단어: 뜻" 을 뽑는다(LLM 폴백) —
    // 폴백이 비면 파싱 결과를 쓴다. 항목이 하나도 없으면 SKIPPED, 폴백 호출이 실패하면 concept 단계 FAILED
    private ChunkOutcome runVocab(int index, String text, List<Fragment> sentences, StagedPrompts prompts,
                                  StagedModels models, List<LlmCallRecord> calls, String routeReason, long start) {
        List<VocabEntry> entries = VocabParser.parse(text).stream()
                .map(entry -> entry.located(EvidenceLocator.locate(entry.evidence(), sentences)))
                .toList();
        String title = rangeTitle(entries);
        String learningGoal = null;
        if (entries.size() < VOCAB_MIN_PARSED) {
            try {
                ConceptStage.Result concept = conceptStage.run(text, prompts, models.concept(), null, index);
                calls.add(concept.call());
                List<VocabEntry> extracted = VocabParser.fromConcepts(concept.concepts(), sentences);
                if (!extracted.isEmpty()) {
                    entries = extracted;
                    title = concept.title();
                    learningGoal = concept.learningGoal();
                }
            } catch (Exception e) {
                log.warn("단계 파이프라인 단어장 폴백 실패 [chunk={}]", index, e);
                return new ChunkOutcome(index, ChunkStatus.FAILED, STAGE_CONCEPT, describe(e), title, learningGoal,
                        List.of(), List.of(), 0, List.of(), calls, elapsed(start), KnowledgeType.VOCAB, routeReason,
                        entries);
            }
        }
        ChunkStatus status = entries.isEmpty() ? ChunkStatus.SKIPPED : ChunkStatus.COMPLETED;
        log.info("단계 파이프라인 단어장 [chunk={}, entries={}, status={}]", index, entries.size(), status);
        return new ChunkOutcome(index, status, null, null, title, learningGoal, List.of(), List.of(), 0, List.of(),
                calls, elapsed(start), KnowledgeType.VOCAB, routeReason, entries);
    }

    // 파싱한 단어장 청크 제목 — 첫 단어 ~ 마지막 단어(개념 단계가 없어 모델 제목이 없다). 항목이 없으면 null(저장 단계가 "주제 n")
    private static String rangeTitle(List<VocabEntry> entries) {
        if (entries.isEmpty()) {
            return null;
        }
        return entries.get(0).term() + " ~ " + entries.get(entries.size() - 1).term();
    }

    // 개념을 GENERATE_BATCH_CONCEPTS 개씩 나눠 묶음마다 생성 → 필터를 병렬로 돈다. 한 번에 84문항(개념 28 × 3)을 요청한 생성 호출이
    // 빈 배열로 끝났다(2026-10-21 실측, 42문항까지는 정상). 묶음 안에서는 개념 번호를 1 부터 다시 매겨 프롬프트에 넣고, 돌아온 문항의
    // conceptIndex 는 청크 전체 번호로 되돌린다. 퍼밋은 각 단계가 호출마다 잡는다(묶음이 쥐지 않음). 실패는 묶음마다 담아 돌려준다
    private List<BatchResult> runBatches(String text, List<Fragment> sentences, List<Concept> concepts,
                                         StagedPrompts prompts, StagedModels models, int quizzesPerConcept,
                                         Integer keepPerConcept, Set<String> excludedRules,
                                         Map<String, String> ruleOverrides, int index, Runnable batchStep) {
        List<CompletableFuture<BatchResult>> futures = new ArrayList<>();
        for (int from = 0; from < concepts.size(); from += GENERATE_BATCH_CONCEPTS) {
            int offset = from;
            List<Concept> slice = concepts.subList(from, Math.min(concepts.size(), from + GENERATE_BATCH_CONCEPTS));
            futures.add(CompletableFuture.supplyAsync(() -> runBatch(text, sentences, slice, offset, prompts, models,
                    quizzesPerConcept, keepPerConcept, excludedRules, ruleOverrides, index, batchStep), executor));
        }
        return futures.stream().map(CompletableFuture::join).toList();
    }

    private BatchResult runBatch(String text, List<Fragment> sentences, List<Concept> slice, int offset,
                                 StagedPrompts prompts, StagedModels models, int quizzesPerConcept,
                                 Integer keepPerConcept, Set<String> excludedRules, Map<String, String> ruleOverrides,
                                 int index, Runnable batchStep) {
        List<Concept> local = new ArrayList<>(slice.size());
        for (int i = 0; i < slice.size(); i++) {
            local.add(new Concept(i + 1, slice.get(i).name(), slice.get(i).definition()));
        }
        List<LlmCallRecord> calls = new ArrayList<>();
        List<GeneratedQuiz> localQuizzes = List.of();
        int dropped = 0;
        String stage = STAGE_GENERATE;
        try {
            GeneratedBatch generation = generateBatch(text, sentences, local, prompts, models, quizzesPerConcept, index,
                    calls);
            localQuizzes = generation.quizzes();
            dropped = generation.dropped();
            batchStep.run();

            stage = STAGE_FILTER;
            FilteredBatch filtered = filterBatch(text, sentences, local, localQuizzes, prompts, models,
                    quizzesPerConcept, keepPerConcept, excludedRules, ruleOverrides, index, calls);
            batchStep.run();
            localQuizzes = filtered.quizzes();
            return new BatchResult(globalize(localQuizzes, offset), dropped, filtered.verdicts(), calls, null);
        } catch (Exception e) {
            return new BatchResult(globalize(localQuizzes, offset), dropped, List.of(), calls,
                    new BatchFailure(stage, e));
        }
    }

    /** 묶음 생성 결과(DEV-694) — 묶음 안 개념 번호(1..k)의 문항(근거 위치 포함)과 형식 불량으로 버린 수. */
    public record GeneratedBatch(List<GeneratedQuiz> quizzes, int dropped) {
    }

    /** 묶음 필터 결과(DEV-694) — 빈 개념 다시 채우기로 늘어난 문항과 그 판정(문항 번호는 quizzes 의 1-base 위치). 유지 상한 전. */
    public record FilteredBatch(List<GeneratedQuiz> quizzes, List<FilterVerdict> verdicts) {
    }

    // 큐 경로 ④(DEV-694) — 개념 묶음 하나(묶음 안 번호 1..k)로 문항을 만들고 근거 위치를 찾는다. 청크 러너의 묶음 생성과 같다
    public GeneratedBatch generateBatch(String text, List<Fragment> sentences, List<Concept> localConcepts,
                                        StagedPrompts prompts, StagedModels models, int quizzesPerConcept, int index) {
        return generateBatch(text, sentences, localConcepts, prompts, models, quizzesPerConcept, index,
                new ArrayList<>());
    }

    private GeneratedBatch generateBatch(String text, List<Fragment> sentences, List<Concept> localConcepts,
                                         StagedPrompts prompts, StagedModels models, int quizzesPerConcept, int index,
                                         List<LlmCallRecord> calls) {
        GenerateStage.Result generation = generateStage.run(text, localConcepts, prompts, models.generate(),
                quizzesPerConcept, index);
        calls.add(generation.call());
        List<GeneratedQuiz> located = generation.quizzes().stream()
                .map(quiz -> quiz.located(EvidenceLocator.locate(quiz.evidence(), sentences)))
                .toList();
        return new GeneratedBatch(located, generation.dropped());
    }

    // 큐 경로 ⑤(DEV-694) — 묶음 문항을 필터하고, 켜져 있으면 빈 개념을 한 번 다시 채운다. 청크 러너의 묶음 필터와 같다(유지 상한 전)
    public FilteredBatch filterBatch(String text, List<Fragment> sentences, List<Concept> localConcepts,
                                     List<GeneratedQuiz> quizzes, StagedPrompts prompts, StagedModels models,
                                     int quizzesPerConcept, Integer keepPerConcept, Set<String> excludedRules,
                                     Map<String, String> ruleOverrides, int index) {
        return filterBatch(text, sentences, localConcepts, quizzes, prompts, models, quizzesPerConcept, keepPerConcept,
                excludedRules, ruleOverrides, index, new ArrayList<>());
    }

    private FilteredBatch filterBatch(String text, List<Fragment> sentences, List<Concept> localConcepts,
                                      List<GeneratedQuiz> quizzes, StagedPrompts prompts, StagedModels models,
                                      int quizzesPerConcept, Integer keepPerConcept, Set<String> excludedRules,
                                      Map<String, String> ruleOverrides, int index, List<LlmCallRecord> calls) {
        FilterStage.Result filter = filterStage.run(text, localConcepts, quizzes, prompts, models.filter(), index,
                keepPerConcept, excludedRules, ruleOverrides);
        if (filter.call() != null) {
            calls.add(filter.call());
        }
        if (!refillEmptyConcepts) {
            return new FilteredBatch(quizzes, filter.verdicts());
        }
        Refill refill = refillEmpty(text, sentences, localConcepts, quizzes, filter.verdicts(), prompts, models,
                quizzesPerConcept, keepPerConcept, excludedRules, ruleOverrides, index, calls);
        return new FilteredBatch(refill.quizzes(), refill.verdicts());
    }

    // 유지 문항(DEV-694) — 판정에 개념당 유지 상한을 건 뒤, 유지 판정이거나 판정이 없는 문항을 생성 순서대로. ChunkOutcome.kept 와 같은 규칙
    public static List<GeneratedQuiz> keptQuizzes(List<GeneratedQuiz> quizzes, List<FilterVerdict> verdicts,
                                                  Integer keepPerConcept) {
        List<FilterVerdict> capped = FilterStage.applyKeepCap(verdicts, quizzes, keepPerConcept);
        return new ChunkOutcome(0, ChunkStatus.COMPLETED, null, null, null, null, List.of(), quizzes, 0, capped,
                List.of(), 0L).kept();
    }

    // 큐 경로 ③(DEV-694) — 라우트가 단어장(VOCAB)으로 고른 청크. 개념·생성·필터 없이 단어 항목만(문항은 파일 마무리에서)
    public ChunkOutcome vocab(int index, String text, List<Fragment> sentences, StagedPrompts prompts,
                              StagedModels models, String routeReason) {
        return runVocab(index, text, sentences, prompts, models, new ArrayList<>(), routeReason, System.nanoTime());
    }

    private record Refill(List<GeneratedQuiz> quizzes, List<FilterVerdict> verdicts) {
    }

    // 필터 뒤 유지 문항이 없는 개념만 모아(묶음 안 번호 1..k 로 다시 매김) 생성 → 필터를 한 번 더 돌리고, 결과의 개념 번호·문항 번호를
    // 원래 묶음 번호 뒤에 잇는다. 다시 채워도 비는 개념은 그대로 둔다(세 번째 호출 없음). 재시도 호출의 예외는 1차 결과를 지키려 삼킨다
    private Refill refillEmpty(String text, List<Fragment> sentences, List<Concept> local,
                               List<GeneratedQuiz> quizzes, List<FilterVerdict> verdicts, StagedPrompts prompts,
                               StagedModels models, int quizzesPerConcept, Integer keepPerConcept,
                               Set<String> excludedRules, Map<String, String> ruleOverrides, int index,
                               List<LlmCallRecord> calls) {
        Set<Integer> covered = new java.util.HashSet<>();
        for (FilterVerdict verdict : verdicts) {
            if (verdict.keep()) {
                Integer concept = quizzes.get(verdict.quiz() - 1).conceptIndex();
                if (concept != null) {
                    covered.add(concept);
                }
            }
        }
        List<Concept> empty = local.stream().filter(c -> !covered.contains(c.index())).toList();
        if (empty.isEmpty()) {
            return new Refill(quizzes, verdicts);
        }
        List<Concept> renumbered = new ArrayList<>(empty.size());
        for (int i = 0; i < empty.size(); i++) {
            renumbered.add(new Concept(i + 1, empty.get(i).name(), empty.get(i).definition()));
        }
        try {
            GenerateStage.Result generation = generateStage.run(text, renumbered, prompts, models.generate(),
                    quizzesPerConcept, index);
            calls.add(generation.call());
            List<GeneratedQuiz> extra = generation.quizzes().stream()
                    .map(quiz -> quiz.located(EvidenceLocator.locate(quiz.evidence(), sentences)))
                    .toList();
            FilterStage.Result filter = filterStage.run(text, renumbered, extra, prompts, models.filter(), index,
                    keepPerConcept, excludedRules, ruleOverrides);
            if (filter.call() != null) {
                calls.add(filter.call());
            }
            List<GeneratedQuiz> merged = new ArrayList<>(quizzes);
            for (GeneratedQuiz quiz : extra) {
                Integer mapped = quiz.conceptIndex() == null || quiz.conceptIndex() < 1
                        || quiz.conceptIndex() > empty.size() ? null : empty.get(quiz.conceptIndex() - 1).index();
                merged.add(new GeneratedQuiz(quiz.question(), quiz.answer(), quiz.choices(), mapped, quiz.negative(),
                        quiz.evidence(), quiz.pages(), quiz.evidenceMatched()));
            }
            List<FilterVerdict> mergedVerdicts = new ArrayList<>(verdicts);
            for (FilterVerdict verdict : filter.verdicts()) {
                mergedVerdicts.add(renumber(verdict, quizzes.size()));
            }
            long recovered = filter.verdicts().stream().filter(FilterVerdict::keep).count();
            log.info("단계 파이프라인 빈 개념 다시 채우기 [chunk={}, concepts={}, quizzes={}, kept={}]", index, empty.size(),
                    extra.size(), recovered);
            return new Refill(merged, mergedVerdicts);
        } catch (Exception e) {
            log.warn("단계 파이프라인 빈 개념 다시 채우기 실패 — 1차 결과 유지 [chunk={}, concepts={}, cause={}]", index,
                    empty.size(), describe(e));
            return new Refill(quizzes, verdicts);
        }
    }

    private static List<GeneratedQuiz> globalize(List<GeneratedQuiz> quizzes, int offset) {
        return quizzes.stream()
                .map(q -> new GeneratedQuiz(q.question(), q.answer(), q.choices(),
                        q.conceptIndex() == null ? null : q.conceptIndex() + offset, q.negative(), q.evidence(),
                        q.pages(), q.evidenceMatched()))
                .toList();
    }

    private static FilterVerdict renumber(FilterVerdict verdict, int quizOffset) {
        return new FilterVerdict(verdict.quiz() + quizOffset, verdict.keep(), verdict.reason(), verdict.score(),
                verdict.overflow(), verdict.unmatched());
    }

    private record BatchFailure(String stage, Exception cause) {
    }

    private record BatchResult(List<GeneratedQuiz> generated, int dropped, List<FilterVerdict> verdicts,
                               List<LlmCallRecord> calls, BatchFailure failure) {
    }

    static String describe(Throwable e) {
        return e.getClass().getSimpleName() + (e.getMessage() == null ? "" : ": " + e.getMessage());
    }

    private static long elapsed(long startNanos) {
        return (System.nanoTime() - startNanos) / 1_000_000;
    }
}
