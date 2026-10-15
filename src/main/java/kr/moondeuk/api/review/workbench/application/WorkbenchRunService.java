package kr.moondeuk.api.review.workbench.application;

import kr.moondeuk.api.content.domain.Content;
import kr.moondeuk.api.content.domain.FileType;
import kr.moondeuk.api.content.repository.ContentRepository;
import kr.moondeuk.api.review.generation.application.PdfTranscriptionService;
import kr.moondeuk.api.review.generation.application.SplitPreviewService;
import kr.moondeuk.api.review.generation.exception.ContentAccessDeniedException;
import kr.moondeuk.api.review.generation.infrastructure.ai.EmbeddingClient;
import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.chunk.Chunk;
import kr.moondeuk.api.review.workbench.application.pipeline.PipelineContext;
import kr.moondeuk.api.review.workbench.application.pipeline.QuizPipeline;
import kr.moondeuk.api.review.workbench.domain.CostAggregator;
import kr.moondeuk.api.review.workbench.domain.PipelineCost;
import kr.moondeuk.api.review.workbench.domain.PipelineMetrics;
import kr.moondeuk.api.review.workbench.domain.PipelineOutcome;
import kr.moondeuk.api.review.workbench.domain.PipelineResult;
import kr.moondeuk.api.review.workbench.domain.RunSlot;
import kr.moondeuk.api.review.workbench.domain.SplitOptions;
import kr.moondeuk.api.review.workbench.domain.WorkbenchRun;
import kr.moondeuk.api.review.workbench.exception.WorkbenchRunAccessDeniedException;
import kr.moondeuk.api.review.workbench.exception.WorkbenchRunNotFoundException;
import kr.moondeuk.api.review.workbench.infrastructure.WorkbenchRunFileStore;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.task.TaskExecutor;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Collectors;

// 청킹 파이프라인 비교 워크벤치 (DEV-442) — 한 문서를 분할 1회 후 여러 파이프라인에 병렬로 태우고 결과·지표를 같은 형태로 남긴다.
// 분할·소유권 검증은 요청 스레드에서(400/403/404가 그대로 매핑), 오케스트레이션은 가상 스레드 실행기에서.
// pdf·ppt·pptx는 분할 대신 운영 텍스트 변환(PdfTranscriptionService, DEV-422)으로 청크를 만든다 — LLM 호출이라 오케스트레이션 쪽에서 돌고 실패는 run FAILED.
// 파이프라인 실패는 격리되고(outcome FAILED), 실행 자체의 실패(지표 계산 등)만 run FAILED.
@Slf4j
@Service
public class WorkbenchRunService {

    // 텍스트 변환 LLM 호출의 트레이스 키 — 슬롯 키(파이프라인 id[#n])와 겹치지 않아 비용이 슬롯과 따로 집계된다
    static final String TRANSCRIBE_TRACE_KEY = "transcribe";

    private final SplitPreviewService splitPreviewService;
    private final ContentRepository contentRepository;
    private final PdfTranscriptionService transcriptionService;
    private final Map<String, QuizPipeline> pipelines;
    private final EmbeddingClient embeddingClient;
    private final WorkbenchRunRegistry registry;
    private final WorkbenchMetricsService metricsService;
    private final WorkbenchRunFileStore fileStore;
    private final WorkbenchCostSource costSource;
    private final TaskExecutor executor;
    private final Clock clock;
    private final int defaultBudget;
    private final String defaultSummaryModel;
    private final String defaultGenerationModel;
    // 한 실행의 슬롯 상한 — UI 슬롯 4개와 맞춘다
    static final int MAX_SLOTS = 4;

    public WorkbenchRunService(SplitPreviewService splitPreviewService,
                               ContentRepository contentRepository,
                               PdfTranscriptionService transcriptionService,
                               List<QuizPipeline> pipelines,
                               EmbeddingClient embeddingClient,
                               WorkbenchRunRegistry registry,
                               WorkbenchMetricsService metricsService,
                               WorkbenchRunFileStore fileStore,
                               WorkbenchCostSource costSource,
                               @Qualifier("virtualTaskExecutor") TaskExecutor executor,
                               Clock clock,
                               // 예산 미지정 시 운영 생성과 같은 문서당 목표 문항 수(CLUSTER_TOTAL_BUDGET)를 쓴다 — 비교 실험의 기준선이 운영과 같도록
                               @Value("${app.review.generation.cluster.total-budget:30}") int defaultBudget,
                               // 요약 모델 미지정 시 기본 — 운영 클러스터 요약 모델 설정과 같다(슬롯 옵션 summaryModelId 가 덮어쓴다)
                               @Value("${app.workbench.default-summary-model}") String defaultSummaryModel,
                               // 생성 모델 미지정 시 기본 — 운영 생성 모델 설정(CLUSTER_GENERATION_MODEL_ID)과 같다. /api/dev/config 의
                               // defaultGenerationModel("(기본)" 표시)과 같은 값이라 표시와 실행이 어긋나지 않는다 (DEV-590)
                               @Value("${app.review.generation.cluster.generation-model-id}") String defaultGenerationModel) {
        this.splitPreviewService = splitPreviewService;
        this.contentRepository = contentRepository;
        this.transcriptionService = transcriptionService;
        this.pipelines = pipelines.stream().collect(Collectors.toMap(QuizPipeline::id, Function.identity()));
        this.embeddingClient = embeddingClient;
        this.registry = registry;
        this.metricsService = metricsService;
        this.fileStore = fileStore;
        this.costSource = costSource;
        this.executor = executor;
        this.clock = clock;
        this.defaultBudget = defaultBudget;
        this.defaultSummaryModel = defaultSummaryModel.trim();
        this.defaultGenerationModel = defaultGenerationModel == null || defaultGenerationModel.isBlank() ? null
                : defaultGenerationModel.strip();
    }

    public WorkbenchRun start(String memberId, String fileId, List<String> pipelineIds, String summaryModelId,
                              Map<String, Map<String, Object>> options) {
        return start(memberId, fileId, pipelineIds, summaryModelId, null, null, options);
    }

    public WorkbenchRun start(String memberId, String fileId, List<String> pipelineIds, String summaryModelId,
                              String generationModelId, Integer totalBudget, Map<String, Map<String, Object>> options) {
        return start(memberId, fileId, pipelineIds, summaryModelId, generationModelId, totalBudget, options, null);
    }

    // generationModelId: null·공백이면 운영 생성 모델 설정(app.review.generation.cluster.generation-model-id). options: 파이프라인 id → 그 파이프라인 몫의 오버라이드(모르는 id는 무시).
    // split: 실행 단위 청킹 오버라이드 — 분할은 1회라 모든 파이프라인에 같이 적용된다 (null이면 기본값).
    public WorkbenchRun start(String memberId, String fileId, List<String> pipelineIds, String summaryModelId,
                              String generationModelId, Integer totalBudget, Map<String, Map<String, Object>> options,
                              SplitOptions split) {
        return start(memberId, fileId, pipelineIds, summaryModelId, generationModelId, totalBudget, options, split,
                null);
    }

    // 옛 형식 — 파이프라인 id마다 슬롯 하나(id별 옵션). label: 사용자 실행 메모(선택)
    public WorkbenchRun start(String memberId, String fileId, List<String> pipelineIds, String summaryModelId,
                              String generationModelId, Integer totalBudget, Map<String, Map<String, Object>> options,
                              SplitOptions split, String label) {
        if (pipelineIds == null || pipelineIds.isEmpty()) {
            throw new IllegalArgumentException("pipelines는 하나 이상이어야 합니다");
        }
        return startSlots(memberId, fileId, summaryModelId, generationModelId, totalBudget, split, label,
                RunSlot.fromPipelines(pipelineIds, options));
    }

    // 슬롯(파이프라인 + 옵션) 목록으로 시작 — 같은 파이프라인을 다른 옵션으로 여러 번 태운다. 키는 여기서 부여한다.
    public WorkbenchRun startSlots(String memberId, String fileId, String summaryModelId, String generationModelId,
                                   Integer totalBudget, SplitOptions split, String label, List<RunSlot> requested) {
        return startSlots(memberId, fileId, summaryModelId, generationModelId, totalBudget, split, label, requested,
                null);
    }

    // summaryModelId·generationModelId·transcribeModelId 는 실행 기본값(null·공백이면 서버 기본) — 슬롯 옵션의 같은 키가 호출별로 덮어쓴다.
    // transcribeModelId 는 pdf·ppt·pptx 에서만 의미가 있고 md·txt 실행에서는 무시한다
    public WorkbenchRun startSlots(String memberId, String fileId, String summaryModelId, String generationModelId,
                                   Integer totalBudget, SplitOptions split, String label, List<RunSlot> requested,
                                   String transcribeModelId) {
        String summaryModel = summaryModelId == null || summaryModelId.isBlank() ? defaultSummaryModel : summaryModelId.strip();
        if (requested == null || requested.isEmpty()) {
            throw new IllegalArgumentException("슬롯은 하나 이상이어야 합니다");
        }
        if (requested.size() > MAX_SLOTS) {
            throw new IllegalArgumentException("슬롯은 최대 " + MAX_SLOTS + "개입니다: " + requested.size());
        }
        for (RunSlot slot : requested) {
            if (!pipelines.containsKey(slot.pipeline())) {
                throw new IllegalArgumentException("알 수 없는 파이프라인: " + slot.pipeline() + " (등록: "
                        + pipelines.keySet() + ")");
            }
        }
        List<RunSlot> slots = RunSlot.assignKeys(requested);
        // 텍스트 변환 대상이면 청크는 오케스트레이션에서 만든다(chunkCount 0으로 시작) — 청킹 오버라이드는 페이지 창에 적용되지 않아 기록하지 않는다
        Content transcribed = transcriptionSource(memberId, fileId);
        List<Chunk> splitChunks = transcribed != null ? null : split == null
                ? splitPreviewService.preview(memberId, fileId, null, null, null)
                : splitPreviewService.preview(memberId, fileId, split.minChars(), split.maxChars(),
                        split.forceMergeChars());

        String runTranscribeModel = transcribed == null ? null : transcribeModel(transcribeModelId);
        WorkbenchRun run = WorkbenchRun.startSlots(UUID.randomUUID().toString(), memberId, fileId, summaryModel,
                slots, splitChunks == null ? 0 : splitChunks.size(), clock.instant())
                .withSplit(transcribed != null ? null : split)
                .withTranscribeModelId(runTranscribeModel)
                .withLabel(label == null || label.isBlank() ? null : label.strip());
        registry.put(run);
        int budget = totalBudget != null ? totalBudget : defaultBudget;
        String generationModel = generationModelId == null || generationModelId.isBlank() ? defaultGenerationModel
                : generationModelId.trim();
        // 청크 그룹 — md·txt 는 분할 청크 하나를 모두 공유, 텍스트 변환은 슬롯 옵션 transcribeModelId(없으면 실행 기본)별로 묶어 모델당 1회만 변환
        Map<String, List<RunSlot>> groups = new LinkedHashMap<>();
        for (RunSlot slot : slots) {
            String model = transcribed == null ? "" : slotTranscribeModel(slot, runTranscribeModel);
            groups.computeIfAbsent(model, key -> new ArrayList<>()).add(slot);
        }
        executor.execute(() -> orchestrate(run.runId(), transcribed, splitChunks, groups, summaryModel, generationModel, budget));
        return run;
    }

    private static String slotTranscribeModel(RunSlot slot, String runDefault) {
        Object value = slot.options().get("transcribeModelId");
        return value instanceof String text && !text.isBlank() ? text.strip() : runDefault;
    }

    // 운영 GenerationRouter의 텍스트 변환 대상(pdf·ppt·pptx — ppt 계열 Content는 업로드 때 렌더링된 PDF를 가리킨다)이면 소유권 확인 후 돌려준다.
    // 그 밖(없는 파일·다른 형식 포함)은 null — 검증과 400/403/404는 기존 분할 경로가 맡는다.
    private Content transcriptionSource(String memberId, String fileId) {
        if (fileId == null || fileId.isBlank()) {
            return null;
        }
        Content content = contentRepository.findById(fileId).orElse(null);
        if (content == null || !isTranscribed(content.getFileType())) {
            return null;
        }
        if (!content.isOwnedBy(memberId)) {
            throw new ContentAccessDeniedException();
        }
        return content;
    }

    private static boolean isTranscribed(FileType fileType) {
        return fileType == FileType.PDF || fileType == FileType.PPT || fileType == FileType.PPTX;
    }

    private String transcribeModel(String requested) {
        return requested == null || requested.isBlank() ? transcriptionService.defaultModelId() : requested.strip();
    }

    // 변환 모델 그룹 하나의 청크 — 끝나면 그 그룹 슬롯들의 청크 수를 기록한다
    private List<Chunk> transcribe(String runId, Content content, String modelId, List<String> slotKeys) {
        WorkbenchTraceContext.enter(runId, TRANSCRIBE_TRACE_KEY);
        try {
            List<Chunk> chunks = transcriptionService.transcribe(content, modelId);
            registry.update(runId, run -> run.withSlotChunkCounts(slotKeys, chunks.size()));
            return chunks;
        } finally {
            WorkbenchTraceContext.exit();
        }
    }

    // UI가 체크박스로 보여줄 등록 파이프라인 — 클러스터링 등 새 구현체가 붙으면 자동 포함
    public List<String> pipelineIds() {
        return pipelines.keySet().stream().sorted().toList();
    }

    // 메모리에 없으면 저장 파일(runs/<runId>.json)에서 되살려 등록한다 — 앱 재기동 뒤에도 지난 실행을 열어 채점하기 위함
    // (개념 실험). memberId 가 없는 옛 파일은 소유를 확인할 수 없어 없는 것으로 본다
    public WorkbenchRun get(String memberId, String runId) {
        WorkbenchRun run = registry.find(runId)
                .or(() -> fileStore.load(runId).filter(loaded -> loaded.memberId() != null).map(loaded -> {
                    log.info("워크벤치 실행을 파일에서 되살림 [runId={}]", runId);
                    registry.put(loaded);
                    return loaded;
                }))
                .orElseThrow(() -> new WorkbenchRunNotFoundException(runId));
        if (!run.isOwnedBy(memberId)) {
            throw new WorkbenchRunAccessDeniedException();
        }
        return run;
    }

    // groups: 청크 그룹(변환 모델 → 슬롯들). 변환 그룹은 병렬로 변환하고, 같은 그룹의 슬롯은 청크·임베딩을 공유한다.
    // 변환 실패는 그 그룹 슬롯의 파이프라인을 못 돌리므로 실행 자체를 FAILED 로 만든다(기존 동작).
    private void orchestrate(String runId, Content transcribed, List<Chunk> splitChunks,
                             Map<String, List<RunSlot>> groups, String summaryModelId, String generationModelId,
                             int budget) {
        try {
            List<CompletableFuture<Void>> futures = new ArrayList<>();
            groups.forEach((model, groupSlots) -> {
                List<String> keys = groupSlots.stream().map(RunSlot::key).toList();
                CompletableFuture<List<Chunk>> chunksFuture = transcribed == null
                        ? CompletableFuture.completedFuture(splitChunks)
                        : CompletableFuture.supplyAsync(() -> transcribe(runId, transcribed, model, keys), executor);
                Supplier<List<float[]>> sharedEmbeddings = memoize(() -> embeddingClient.embedAll(
                        chunksFuture.join().stream().map(Chunk::getText).toList()));
                for (RunSlot slot : groupSlots) {
                    futures.add(chunksFuture.thenAcceptAsync(chunks -> runPipeline(runId, slot, chunks,
                            new PipelineContext(sharedEmbeddings, summaryModelId, generationModelId, budget,
                                    slot.options())), executor));
                }
            });
            CompletableFuture.allOf(futures.toArray(CompletableFuture[]::new)).join();

            Map<String, PipelineMetrics> metrics = metricsService.compute(registry.find(runId).orElseThrow());
            WorkbenchRun completed = registry.update(runId, run -> run.completed(metrics, clock.instant()));
            persist(completed);
        } catch (Exception e) {
            // 변환 그룹 future 의 예외는 CompletionException 으로 감싸여 온다 — 원인 예외를 기록한다
            Throwable cause = e instanceof java.util.concurrent.CompletionException && e.getCause() != null ? e.getCause() : e;
            log.error("워크벤치 실행 실패 [runId={}]", runId, cause);
            registry.update(runId, run -> run.failed(cause.getClass().getSimpleName() + ": " + cause.getMessage(),
                    clock.instant()));
        }
    }

    // LangSmith에서 이 실행의 LLM 호출 실사용량·비용을 불러와 파이프라인별로 합산해 저장한다 (내보내기 지연 — 재호출 가능)
    // 제거 문항 수 — 개념 파이프라인의 meta.removedQuizzes(없으면 0)
    private static int removedQuizCount(PipelineOutcome outcome) {
        if (outcome.result() == null || outcome.result().meta() == null) {
            return 0;
        }
        Object removed = outcome.result().meta().get("removedQuizzes");
        return removed instanceof java.util.List<?> list ? list.size() : 0;
    }

    // 사람 채점 저장 — 슬롯 키와 문항 인덱스가 실행에 있는 것만 받고 verdict는 PASS|FAIL|MISMATCH. 통째 교체 후 파일에도 남긴다.
    // 제거 문항(meta.removedQuizzes)은 "r<인덱스>" 키로 WRONG_REMOVAL(잘못 제거) 라벨만 받는다 — 판정기의 오탐을 사람이 세는 용도.
    public WorkbenchRun grade(String memberId, String runId, Map<String, Map<String, String>> grades) {
        WorkbenchRun run = get(memberId, runId);
        Map<String, Map<String, String>> clean = new java.util.LinkedHashMap<>();
        (grades == null ? Map.<String, Map<String, String>>of() : grades).forEach((slot, verdicts) -> {
            PipelineOutcome outcome = run.outcomes().get(slot);
            if (outcome == null) {
                throw new IllegalArgumentException("실행에 없는 슬롯: " + slot);
            }
            int quizCount = outcome.result() == null ? 0 : outcome.result().quizzes().size();
            int removedCount = removedQuizCount(outcome);
            Map<String, String> cleanVerdicts = new java.util.LinkedHashMap<>();
            (verdicts == null ? Map.<String, String>of() : verdicts).forEach((index, verdict) -> {
                boolean removed = index.startsWith("r");
                int i;
                try {
                    i = Integer.parseInt(removed ? index.substring(1) : index);
                } catch (NumberFormatException e) {
                    throw new IllegalArgumentException("문항 인덱스가 정수가 아님: " + index);
                }
                if (removed) {
                    if (i < 0 || i >= removedCount) {
                        throw new IllegalArgumentException("슬롯 " + slot + "에 없는 제거 문항 인덱스: " + index);
                    }
                    if (!"WRONG_REMOVAL".equals(verdict)) {
                        throw new IllegalArgumentException("제거 문항의 verdict는 WRONG_REMOVAL 만: " + verdict);
                    }
                    cleanVerdicts.put(index, verdict);
                    return;
                }
                if (i < 0 || i >= quizCount) {
                    throw new IllegalArgumentException("슬롯 " + slot + "에 없는 문항 인덱스: " + index);
                }
                // MISMATCH: 문항은 성립하지만 붙은 개념(conceptIndex)과 묻는 대상이 다름 — 개념 단위 실험의 연결 오류 라벨
                if (!"PASS".equals(verdict) && !"FAIL".equals(verdict) && !"MISMATCH".equals(verdict)) {
                    throw new IllegalArgumentException("verdict는 PASS, FAIL, MISMATCH 중 하나: " + verdict);
                }
                cleanVerdicts.put(index, verdict);
            });
            clean.put(slot, cleanVerdicts);
        });
        WorkbenchRun updated = registry.update(runId, r -> r.withGrades(clean));
        persist(updated);
        return registry.find(runId).orElse(updated);
    }

    public WorkbenchRun loadCosts(String memberId, String runId) {
        WorkbenchRun run = get(memberId, runId);
        Map<String, Integer> quizCounts = new java.util.LinkedHashMap<>();
        run.outcomes().forEach((id, outcome) -> quizCounts.put(id,
                outcome.result() == null ? 0 : outcome.result().quizzes().size()));
        List<kr.moondeuk.api.review.workbench.domain.TracedLlmCall> calls;
        try {
            calls = costSource.fetch(runId);
        } catch (IllegalStateException e) {
            // 트레이싱 꺼짐·프로젝트 없음 등 설정 문제 — 사용자에게 400으로 이유를 돌려준다
            throw new IllegalArgumentException(e.getMessage(), e);
        }
        Map<String, PipelineCost> costs = CostAggregator.aggregate(calls, quizCounts);
        WorkbenchRun updated = registry.update(runId, r -> r.withCosts(costs));
        persist(updated);
        return registry.find(runId).orElse(updated);
    }

    // 슬롯 키가 결과·트레이스 식별자 — 같은 파이프라인의 다른 옵션 실행이 섞이지 않는다
    private void runPipeline(String runId, RunSlot slot, List<Chunk> chunks, PipelineContext context) {
        String pipelineId = slot.key();
        long start = System.nanoTime();
        WorkbenchTraceContext.enter(runId, pipelineId);
        try {
            PipelineResult result = pipelines.get(slot.pipeline()).run(chunks, context);
            registry.update(runId, run -> run.withOutcome(pipelineId, PipelineOutcome.succeeded(result, elapsed(start))));
            log.info("워크벤치 파이프라인 완료 [runId={}, pipeline={}, quizzes={}, {}ms]",
                    runId, pipelineId, result.quizzes().size(), elapsed(start));
        } catch (Exception e) {
            log.error("워크벤치 파이프라인 실패 [runId={}, pipeline={}]", runId, pipelineId, e);
            registry.update(runId, run -> run.withOutcome(pipelineId, PipelineOutcome.failed(e, elapsed(start))));
        } finally {
            WorkbenchTraceContext.exit();
        }
    }

    // 파일 저장 실패는 결과를 잃게 하지 않는다 — 메모리 결과는 GET으로 여전히 조회 가능하므로 persistError만 남긴다
    private void persist(WorkbenchRun run) {
        try {
            fileStore.save(run);
        } catch (Exception e) {
            log.error("워크벤치 실행 파일 저장 실패 [runId={}]", run.runId(), e);
            registry.update(run.runId(), r -> r.withPersistError(e.getMessage()));
        }
    }

    // 최초 호출자가 계산을 시작하고 동시 호출자는 같은 future를 기다린다 — 실패도 모두에게 같은 예외로 전파
    private static <T> Supplier<T> memoize(Supplier<T> supplier) {
        AtomicReference<CompletableFuture<T>> holder = new AtomicReference<>();
        return () -> {
            CompletableFuture<T> future = holder.get();
            if (future == null) {
                CompletableFuture<T> created = new CompletableFuture<>();
                if (holder.compareAndSet(null, created)) {
                    try {
                        created.complete(supplier.get());
                    } catch (Throwable t) {
                        created.completeExceptionally(t);
                    }
                    future = created;
                } else {
                    future = holder.get();
                }
            }
            return future.join();
        };
    }

    private static long elapsed(long startNanos) {
        return (System.nanoTime() - startNanos) / 1_000_000;
    }
}
