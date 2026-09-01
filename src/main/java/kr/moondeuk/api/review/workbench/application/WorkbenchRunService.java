package kr.moondeuk.api.review.workbench.application;

import kr.moondeuk.api.review.generation.application.SplitPreviewService;
import kr.moondeuk.api.review.generation.infrastructure.ai.EmbeddingClient;
import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.chunk.Chunk;
import kr.moondeuk.api.review.workbench.application.pipeline.PipelineContext;
import kr.moondeuk.api.review.workbench.application.pipeline.QuizPipeline;
import kr.moondeuk.api.review.workbench.domain.CostAggregator;
import kr.moondeuk.api.review.workbench.domain.PipelineCost;
import kr.moondeuk.api.review.workbench.domain.PipelineMetrics;
import kr.moondeuk.api.review.workbench.domain.PipelineOutcome;
import kr.moondeuk.api.review.workbench.domain.PipelineResult;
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
// 파이프라인 실패는 격리되고(outcome FAILED), 실행 자체의 실패(지표 계산 등)만 run FAILED.
@Slf4j
@Service
public class WorkbenchRunService {

    private final SplitPreviewService splitPreviewService;
    private final Map<String, QuizPipeline> pipelines;
    private final EmbeddingClient embeddingClient;
    private final WorkbenchRunRegistry registry;
    private final WorkbenchMetricsService metricsService;
    private final WorkbenchRunFileStore fileStore;
    private final WorkbenchCostSource costSource;
    private final TaskExecutor executor;
    private final Clock clock;
    private final int defaultBudget;

    public WorkbenchRunService(SplitPreviewService splitPreviewService,
                               List<QuizPipeline> pipelines,
                               EmbeddingClient embeddingClient,
                               WorkbenchRunRegistry registry,
                               WorkbenchMetricsService metricsService,
                               WorkbenchRunFileStore fileStore,
                               WorkbenchCostSource costSource,
                               @Qualifier("virtualTaskExecutor") TaskExecutor executor,
                               Clock clock,
                               @Value("${stacked.quiz.total-budget:30}") int defaultBudget) {
        this.splitPreviewService = splitPreviewService;
        this.pipelines = pipelines.stream().collect(Collectors.toMap(QuizPipeline::id, Function.identity()));
        this.embeddingClient = embeddingClient;
        this.registry = registry;
        this.metricsService = metricsService;
        this.fileStore = fileStore;
        this.costSource = costSource;
        this.executor = executor;
        this.clock = clock;
        this.defaultBudget = defaultBudget;
    }

    public WorkbenchRun start(String memberId, String fileId, List<String> pipelineIds, String summaryModelId,
                              Map<String, Map<String, Object>> options) {
        return start(memberId, fileId, pipelineIds, summaryModelId, null, null, options);
    }

    // generationModelId: null이면 프로덕션 기본 생성 모델. options: 파이프라인 id → 그 파이프라인 몫의 오버라이드(모르는 id는 무시).
    public WorkbenchRun start(String memberId, String fileId, List<String> pipelineIds, String summaryModelId,
                              String generationModelId, Integer totalBudget, Map<String, Map<String, Object>> options) {
        if (summaryModelId == null || summaryModelId.isBlank()) {
            throw new IllegalArgumentException("summaryModelId는 필수입니다");
        }
        if (pipelineIds == null || pipelineIds.isEmpty()) {
            throw new IllegalArgumentException("pipelines는 하나 이상이어야 합니다");
        }
        for (String id : pipelineIds) {
            if (!pipelines.containsKey(id)) {
                throw new IllegalArgumentException("알 수 없는 파이프라인: " + id + " (등록: " + pipelines.keySet() + ")");
            }
        }
        List<Chunk> chunks = splitPreviewService.preview(memberId, fileId, null, null, null);

        WorkbenchRun run = WorkbenchRun.start(UUID.randomUUID().toString(), memberId, fileId, summaryModelId,
                pipelineIds, chunks.size(), clock.instant());
        registry.put(run);
        int budget = totalBudget != null ? totalBudget : defaultBudget;
        Map<String, Map<String, Object>> safeOptions = options == null ? Map.of() : options;
        String generationModel = generationModelId == null || generationModelId.isBlank() ? null : generationModelId.trim();
        executor.execute(() -> orchestrate(run.runId(), chunks, pipelineIds, summaryModelId, generationModel, budget,
                safeOptions));
        return run;
    }

    // UI가 체크박스로 보여줄 등록 파이프라인 — 클러스터링 등 새 구현체가 붙으면 자동 포함
    public List<String> pipelineIds() {
        return pipelines.keySet().stream().sorted().toList();
    }

    public WorkbenchRun get(String memberId, String runId) {
        WorkbenchRun run = registry.find(runId).orElseThrow(() -> new WorkbenchRunNotFoundException(runId));
        if (!run.isOwnedBy(memberId)) {
            throw new WorkbenchRunAccessDeniedException();
        }
        return run;
    }

    private void orchestrate(String runId, List<Chunk> chunks, List<String> pipelineIds, String summaryModelId,
                             String generationModelId, int budget, Map<String, Map<String, Object>> options) {
        try {
            Supplier<List<float[]>> sharedEmbeddings = memoize(
                    () -> embeddingClient.embedAll(chunks.stream().map(Chunk::getText).toList()));
            List<CompletableFuture<Void>> futures = pipelineIds.stream()
                    .map(id -> CompletableFuture.runAsync(() -> runPipeline(runId, id, chunks, new PipelineContext(
                            sharedEmbeddings, summaryModelId, generationModelId, budget,
                            options.getOrDefault(id, Map.of()))), executor))
                    .toList();
            CompletableFuture.allOf(futures.toArray(CompletableFuture[]::new)).join();

            Map<String, PipelineMetrics> metrics = metricsService.compute(registry.find(runId).orElseThrow());
            WorkbenchRun completed = registry.update(runId, run -> run.completed(metrics, clock.instant()));
            persist(completed);
        } catch (Exception e) {
            log.error("워크벤치 실행 실패 [runId={}]", runId, e);
            registry.update(runId, run -> run.failed(e.getClass().getSimpleName() + ": " + e.getMessage(),
                    clock.instant()));
        }
    }

    // LangSmith에서 이 실행의 LLM 호출 실사용량·비용을 불러와 파이프라인별로 합산해 저장한다 (내보내기 지연 — 재호출 가능)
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

    private void runPipeline(String runId, String pipelineId, List<Chunk> chunks, PipelineContext context) {
        long start = System.nanoTime();
        WorkbenchTraceContext.enter(runId, pipelineId);
        try {
            PipelineResult result = pipelines.get(pipelineId).run(chunks, context);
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
