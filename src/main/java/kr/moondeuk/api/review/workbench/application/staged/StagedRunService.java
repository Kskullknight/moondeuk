package kr.moondeuk.api.review.workbench.application.staged;

import java.time.Clock;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.function.Supplier;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.task.TaskExecutor;
import org.springframework.stereotype.Service;

import kr.moondeuk.api.content.domain.Content;
import kr.moondeuk.api.content.domain.FileType;
import kr.moondeuk.api.content.repository.ContentRepository;
import kr.moondeuk.api.review.generation.application.dto.LlmCallRecord;
import kr.moondeuk.api.review.generation.exception.ContentAccessDeniedException;
import kr.moondeuk.api.review.generation.exception.ContentNotFoundException;
import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.chunk.Chunk;
import kr.moondeuk.api.review.workbench.application.WorkbenchTraceContext;
import kr.moondeuk.api.review.workbench.application.sentence.SentenceChunker;
import kr.moondeuk.api.review.workbench.application.sentence.SentenceChunking;
import kr.moondeuk.api.review.workbench.domain.staged.ChunkOutcome;
import kr.moondeuk.api.review.workbench.domain.staged.ChunkOutcome.ChunkStatus;
import kr.moondeuk.api.review.workbench.domain.staged.ChunkOutcome.Concept;
import kr.moondeuk.api.review.workbench.domain.staged.ChunkOutcome.FilterVerdict;
import kr.moondeuk.api.review.workbench.domain.staged.ChunkOutcome.GeneratedQuiz;
import kr.moondeuk.api.review.workbench.domain.staged.StagedRun;
import kr.moondeuk.api.review.workbench.domain.staged.StagedRun.ChunkText;
import kr.moondeuk.api.review.workbench.domain.staged.StagedRun.Chunking;
import kr.moondeuk.api.review.workbench.domain.staged.StagedRun.Settings;
import kr.moondeuk.api.review.workbench.domain.staged.StagedRun.Transcription;
import kr.moondeuk.api.review.workbench.exception.WorkbenchRunAccessDeniedException;
import kr.moondeuk.api.review.workbench.exception.WorkbenchRunNotFoundException;
import kr.moondeuk.api.review.workbench.infrastructure.StagedRunFileStore;
import lombok.extern.slf4j.Slf4j;

// 단계 파이프라인(워크벤치 staged) — PDF 를 창 전사 → 전사본 1개 → 문장 임계 청킹 → 청크별 (개념 → 생성 → LLM 필터) 병렬 →
// 통과 문항 합산. 기존 WorkbenchRun·채점·비용과 분리된 독립 실행이다. 검증(404/403/400)은 요청 스레드에서, 오케스트레이션은
// 가상 스레드 실행기에서. 청크 단계 실패는 그 청크만 FAILED 로 격리하고, 전사·청킹 실패만 run FAILED. 청크가 끝날 때마다
// 레지스트리를 원자 교체해 폴링 UI 가 n/m 진행을 본다. 완료·실패 시 파일로 남겨 재기동 후에도 조회할 수 있다.
@Slf4j
@Service
public class StagedRunService {

    static final String TRANSCRIBE_TRACE_KEY = "transcribe";
    static final String STAGE_CONCEPT = "concept";
    static final String STAGE_GENERATE = "generate";
    static final String STAGE_FILTER = "filter";
    // ppt·pptx 는 업로드 시 렌더링 PDF 로 저장되므로 PDF 와 같은 갈래
    private static final Set<FileType> SUPPORTED = EnumSet.of(FileType.PDF, FileType.PPT, FileType.PPTX);

    // 시작 요청 — options·models·prompts 는 null 이면 기본값
    public record StartStagedRun(String fileId, String label, StagedOptions options, StagedModels models,
                                 StagedPrompts prompts) {
    }

    private final ContentRepository contentRepository;
    private final TranscribeStage transcribeStage;
    private final SentenceChunker sentenceChunker;
    private final ConceptStage conceptStage;
    private final GenerateStage generateStage;
    private final FilterStage filterStage;
    private final StagedRunRegistry registry;
    private final StagedRunFileStore fileStore;
    private final StagedPromptDefaults promptDefaults;
    private final TaskExecutor executor;
    private final Clock clock;
    private final String defaultTranscribeModel;
    private final String defaultGenerationModel;

    public StagedRunService(ContentRepository contentRepository,
                            TranscribeStage transcribeStage,
                            SentenceChunker sentenceChunker,
                            ConceptStage conceptStage,
                            GenerateStage generateStage,
                            FilterStage filterStage,
                            StagedRunRegistry registry,
                            StagedRunFileStore fileStore,
                            StagedPromptDefaults promptDefaults,
                            @Qualifier("virtualTaskExecutor") TaskExecutor executor,
                            Clock clock,
                            @Value("${app.review.generation.pdf.transcribe.model-id}") String defaultTranscribeModel,
                            @Value("${app.review.generation.cluster.generation-model-id}")
                            String defaultGenerationModel) {
        this.contentRepository = contentRepository;
        this.transcribeStage = transcribeStage;
        this.sentenceChunker = sentenceChunker;
        this.conceptStage = conceptStage;
        this.generateStage = generateStage;
        this.filterStage = filterStage;
        this.registry = registry;
        this.fileStore = fileStore;
        this.promptDefaults = promptDefaults;
        this.executor = executor;
        this.clock = clock;
        this.defaultTranscribeModel = defaultTranscribeModel;
        this.defaultGenerationModel = defaultGenerationModel;
    }

    public StagedRun start(String memberId, StartStagedRun command) {
        String fileId = command.fileId();
        if (fileId == null || fileId.isBlank()) {
            throw new IllegalArgumentException("fileId 는 필수입니다");
        }
        Content content = contentRepository.findById(fileId).orElseThrow(() -> new ContentNotFoundException(fileId));
        if (!content.isOwnedBy(memberId)) {
            throw new ContentAccessDeniedException();
        }
        if (!SUPPORTED.contains(content.getFileType())) {
            throw new IllegalArgumentException("단계 파이프라인은 pdf·ppt·pptx 만 지원합니다: " + content.getFileType());
        }
        StagedOptions options = command.options() == null ? StagedOptions.defaults() : command.options();
        StagedModels models = (command.models() == null ? new StagedModels(null, null, null, null) : command.models())
                .resolve(defaultTranscribeModel, defaultGenerationModel);
        StagedPrompts prompts = (command.prompts() == null ? new StagedPrompts(null, null, null, null, null, null, null, null)
                : command.prompts()).withDefaults(promptDefaults.defaults());

        StagedRun run = StagedRun.start(UUID.randomUUID().toString(), memberId, fileId, command.label(),
                new Settings(options, models, prompts), clock.instant());
        registry.put(run);
        log.info("단계 파이프라인 시작 [runId={}, file={}, window={}/{}, models={}]", run.runId(), fileId,
                options.pagesPerWindow(), options.overlapPages(), models);
        executor.execute(() -> orchestrate(run.runId(), content));
        return run;
    }

    // 메모리에 없으면 파일에서 되살려 등록한다(재기동 후 조회). 소유 검사는 되살린 뒤 — 남의 실행은 403
    public StagedRun get(String memberId, String runId) {
        StagedRun run = registry.find(runId)
                .or(() -> fileStore.load(runId).map(loaded -> {
                    log.info("단계 파이프라인 실행을 파일에서 되살림 [runId={}]", runId);
                    registry.put(loaded);
                    return loaded;
                }))
                .orElseThrow(() -> new WorkbenchRunNotFoundException(runId));
        if (!run.isOwnedBy(memberId)) {
            throw new WorkbenchRunAccessDeniedException();
        }
        return run;
    }

    public StagedPromptDefaults promptDefaults() {
        return promptDefaults;
    }

    public StagedOptions defaultOptions() {
        return StagedOptions.defaults();
    }

    public StagedModels defaultModels() {
        return new StagedModels(null, null, null, null).resolve(defaultTranscribeModel, defaultGenerationModel);
    }

    private void orchestrate(String runId, Content content) {
        Settings settings = registry.find(runId).orElseThrow().settings();
        try {
            Transcription transcription = traced(runId, TRANSCRIBE_TRACE_KEY, () -> transcribeStage.run(content,
                    settings.options(), settings.prompts(), settings.models().transcribe()));
            registry.update(runId, run -> run.withTranscription(transcription));

            SentenceChunking sentenceChunking = sentenceChunker.chunk(List.of(Chunk.of(transcription.text())),
                    settings.options().chunk());
            Chunking chunking = toChunking(sentenceChunking);
            registry.update(runId, run -> run.withChunking(chunking));

            List<CompletableFuture<Void>> futures = new ArrayList<>();
            for (ChunkText chunk : chunking.chunks()) {
                futures.add(CompletableFuture.runAsync(() -> runChunk(runId, chunk, settings), executor));
            }
            CompletableFuture.allOf(futures.toArray(new CompletableFuture[0])).join();

            StagedRun completed = registry.update(runId, run -> run.completed(clock.instant()));
            log.info("단계 파이프라인 완료 [runId={}, summary={}]", runId, completed.summary());
            persist(completed);
        } catch (Exception e) {
            Throwable cause = e instanceof CompletionException && e.getCause() != null ? e.getCause() : e;
            log.error("단계 파이프라인 실패 [runId={}]", runId, cause);
            StagedRun failed = registry.update(runId, run -> run.failed(describe(cause), clock.instant()));
            persist(failed);
        }
    }

    // 청크 하나 — 개념 → 생성 → 필터. 어느 단계에서 실패해도 그때까지의 산출물·호출 기록을 남기고 그 청크만 FAILED
    private void runChunk(String runId, ChunkText chunk, Settings settings) {
        WorkbenchTraceContext.enter(runId, "chunk-" + chunk.index());
        long start = System.nanoTime();
        List<LlmCallRecord> calls = new ArrayList<>();
        String stage = STAGE_CONCEPT;
        String learningGoal = null;
        List<Concept> concepts = List.of();
        List<GeneratedQuiz> generated = List.of();
        int dropped = 0;
        List<FilterVerdict> verdicts = List.of();
        try {
            ConceptStage.Result concept = conceptStage.run(chunk.text(), settings.prompts(),
                    settings.models().concept(), settings.options().maxConceptsPerChunk(), chunk.index());
            calls.add(concept.call());
            learningGoal = concept.learningGoal();
            concepts = concept.concepts();
            if (concepts.isEmpty()) {
                finishChunk(runId, new ChunkOutcome(chunk.index(), ChunkStatus.SKIPPED, null, null, learningGoal,
                        concepts, generated, dropped, verdicts, calls, elapsed(start)));
                return;
            }

            stage = STAGE_GENERATE;
            GenerateStage.Result generation = generateStage.run(chunk.text(), concepts, settings.prompts(),
                    settings.models().generate(), settings.options().quizzesPerConcept(), chunk.index());
            calls.add(generation.call());
            generated = generation.quizzes();
            dropped = generation.dropped();

            stage = STAGE_FILTER;
            FilterStage.Result filter = filterStage.run(chunk.text(), concepts, generated, settings.prompts(),
                    settings.models().filter(), chunk.index(), settings.options().keepPerConcept());
            if (filter.call() != null) {
                calls.add(filter.call());
            }
            verdicts = filter.verdicts();

            finishChunk(runId, new ChunkOutcome(chunk.index(), ChunkStatus.COMPLETED, null, null, learningGoal,
                    concepts, generated, dropped, verdicts, calls, elapsed(start)));
        } catch (Exception e) {
            log.warn("단계 파이프라인 청크 실패 [runId={}, chunk={}, stage={}]", runId, chunk.index(), stage, e);
            finishChunk(runId, new ChunkOutcome(chunk.index(), ChunkStatus.FAILED, stage, describe(e), learningGoal,
                    concepts, generated, dropped, verdicts, calls, elapsed(start)));
        } finally {
            WorkbenchTraceContext.exit();
        }
    }

    private void finishChunk(String runId, ChunkOutcome outcome) {
        registry.update(runId, run -> run.withChunk(outcome));
    }

    // SentenceChunking → 저장용 Chunking(문장 수·임계·거리·컷·청크 원문)
    private static Chunking toChunking(SentenceChunking chunking) {
        List<ChunkText> chunks = chunking.chunks().stream()
                .map(c -> new ChunkText(c.index(), c.chars(), c.sentenceStart(), c.sentenceEnd(), c.text()))
                .toList();
        return new Chunking(chunking.sentences().size(), chunking.threshold(), chunking.options().percentile(),
                Arrays.stream(chunking.distances()).boxed().toList(), chunking.plan().finalCuts(), chunks);
    }

    private static <T> T traced(String runId, String key, Supplier<T> call) {
        WorkbenchTraceContext.enter(runId, key);
        try {
            return call.get();
        } finally {
            WorkbenchTraceContext.exit();
        }
    }

    // 파일 저장 실패는 결과를 잃게 하지 않는다 — 메모리 결과는 GET 으로 여전히 조회 가능하므로 persistError 만 남긴다
    private void persist(StagedRun run) {
        try {
            fileStore.save(run);
        } catch (Exception e) {
            log.error("단계 파이프라인 실행 파일 저장 실패 [runId={}]", run.runId(), e);
            registry.update(run.runId(), r -> r.withPersistError(e.getMessage()));
        }
    }

    private static String describe(Throwable e) {
        return e.getClass().getSimpleName() + (e.getMessage() == null ? "" : ": " + e.getMessage());
    }

    private static long elapsed(long startNanos) {
        return (System.nanoTime() - startNanos) / 1_000_000;
    }
}
