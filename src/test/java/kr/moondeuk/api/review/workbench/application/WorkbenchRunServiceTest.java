package kr.moondeuk.api.review.workbench.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import kr.moondeuk.api.content.domain.Content;
import kr.moondeuk.api.content.domain.FileType;
import kr.moondeuk.api.content.repository.ContentRepository;
import kr.moondeuk.api.review.generation.application.PdfTranscriptionService;
import kr.moondeuk.api.review.generation.application.SplitPreviewService;
import kr.moondeuk.api.review.generation.exception.ContentAccessDeniedException;
import kr.moondeuk.api.review.generation.exception.ContentNotFoundException;
import kr.moondeuk.api.review.generation.infrastructure.ai.EmbeddingClient;
import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.chunk.Chunk;
import kr.moondeuk.api.review.workbench.application.pipeline.PipelineContext;
import kr.moondeuk.api.review.workbench.application.pipeline.QuizPipeline;
import kr.moondeuk.api.review.workbench.domain.PipelineMetrics;
import kr.moondeuk.api.review.workbench.domain.PipelineResult;
import kr.moondeuk.api.review.workbench.domain.PipelineStatus;
import kr.moondeuk.api.review.workbench.domain.RunSlot;
import kr.moondeuk.api.review.workbench.domain.RunStatus;
import kr.moondeuk.api.review.workbench.domain.SplitOptions;
import kr.moondeuk.api.review.workbench.domain.WorkbenchRun;
import kr.moondeuk.api.review.workbench.exception.WorkbenchRunAccessDeniedException;
import kr.moondeuk.api.review.workbench.exception.WorkbenchRunNotFoundException;
import kr.moondeuk.api.review.workbench.infrastructure.WorkbenchRunFileStore;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.task.SyncTaskExecutor;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

class WorkbenchRunServiceTest {

    private static final String MEMBER = "member-1";
    private static final String FILE = "file-1";
    private static final List<Chunk> CHUNKS = List.of(Chunk.of("청크0"), Chunk.of("청크1"));
    private static final PipelineResult EMPTY = new PipelineResult(List.of(), List.of(), List.of(), Map.of());

    private static final String PDF_FILE = "pdf-1";
    private static final Content PDF = Content.create(PDF_FILE, MEMBER, "강의.pdf", FileType.PDF, 1024L, "s3://pdf");

    private SplitPreviewService splitPreviewService;
    private ContentRepository contentRepository;
    private PdfTranscriptionService transcriptionService;
    private EmbeddingClient embeddingClient;
    private WorkbenchMetricsService metricsService;
    private WorkbenchRunFileStore fileStore;
    private WorkbenchCostSource costSource;
    private WorkbenchRunRegistry registry;
    private QuizPipeline okPipeline;
    private QuizPipeline failingPipeline;

    @BeforeEach
    void setUp() {
        splitPreviewService = mock(SplitPreviewService.class);
        when(splitPreviewService.preview(MEMBER, FILE, null, null, null)).thenReturn(CHUNKS);
        contentRepository = mock(ContentRepository.class);
        when(contentRepository.findById(PDF_FILE)).thenReturn(Optional.of(PDF));
        transcriptionService = mock(PdfTranscriptionService.class);
        embeddingClient = mock(EmbeddingClient.class);
        when(embeddingClient.embedAll(anyList())).thenReturn(List.of(new float[]{1f}, new float[]{1f}));
        metricsService = mock(WorkbenchMetricsService.class);
        when(metricsService.compute(any())).thenReturn(Map.of("ok", new PipelineMetrics(0, null, 0, 0, 0, 0L)));
        fileStore = mock(WorkbenchRunFileStore.class);
        costSource = mock(WorkbenchCostSource.class);
        registry = new WorkbenchRunRegistry();
        okPipeline = pipeline("ok", ctx -> EMPTY);
        failingPipeline = pipeline("boom", ctx -> {
            throw new IllegalStateException("마진 초과");
        });
    }

    private static QuizPipeline pipeline(String id, java.util.function.Function<PipelineContext, PipelineResult> body) {
        return new QuizPipeline() {
            @Override
            public String id() {
                return id;
            }

            @Override
            public PipelineResult run(List<Chunk> chunks, PipelineContext context) {
                return body.apply(context);
            }
        };
    }

    private WorkbenchRunService service(QuizPipeline... pipelines) {
        return new WorkbenchRunService(splitPreviewService, contentRepository, transcriptionService,
                List.of(pipelines), embeddingClient, registry,
                metricsService, fileStore, costSource, new SyncTaskExecutor(),
                Clock.fixed(Instant.parse("2026-08-25T00:00:00Z"), ZoneOffset.UTC), 25, "default-summary",
                "default-generation");
    }

    @Test
    void 요약_모델을_생략하거나_비우면_서버_기본_요약_모델을_쓴다() {
        // given
        java.util.List<String> seen = new java.util.ArrayList<>();
        QuizPipeline probe = pipeline("probe", ctx -> {
            seen.add(ctx.summaryModelId());
            return EMPTY;
        });
        WorkbenchRunService service = service(probe);

        // when
        service.start(MEMBER, FILE, List.of("probe"), null, Map.of());
        service.start(MEMBER, FILE, List.of("probe"), " ", Map.of());
        WorkbenchRun chosen = service.start(MEMBER, FILE, List.of("probe"), " my-model ", Map.of());

        // then
        assertThat(seen).containsExactly("default-summary", "default-summary", "my-model");
        assertThat(chosen.summaryModelId()).isEqualTo("my-model");
    }

    @Test
    void 슬롯별_텍스트_변환_모델로_모델당_한_번만_변환하고_슬롯마다_자기_청크를_쓴다() {
        // given — a·c 는 haiku(3청크), b 는 기본 모델(2청크)
        when(transcriptionService.defaultModelId()).thenReturn("default-model");
        when(transcriptionService.transcribe(PDF, "haiku"))
                .thenReturn(List.of(Chunk.of("1"), Chunk.of("2"), Chunk.of("3")));
        when(transcriptionService.transcribe(PDF, "default-model")).thenReturn(List.of(Chunk.of("1"), Chunk.of("2")));
        Map<String, Integer> seen = new java.util.concurrent.ConcurrentHashMap<>();
        QuizPipeline probe = new QuizPipeline() {
            @Override
            public String id() {
                return "probe";
            }

            @Override
            public PipelineResult run(List<Chunk> chunks, PipelineContext context) {
                seen.put(WorkbenchTraceContext.pipeline(), chunks.size());
                return EMPTY;
            }
        };
        List<RunSlot> slots = List.of(
                new RunSlot(null, "probe", Map.of("transcribeModelId", "haiku")),
                new RunSlot(null, "probe", Map.of()),
                new RunSlot(null, "probe", Map.of("transcribeModelId", " haiku ")));

        // when
        WorkbenchRun started = service(probe).startSlots(MEMBER, PDF_FILE, null, null, null, null, null, slots, null);
        WorkbenchRun run = registry.find(started.runId()).orElseThrow();

        // then — 변환은 모델마다 1회, 슬롯별 청크 수가 기록되고 실행 청크 수는 최대값
        verify(transcriptionService, times(1)).transcribe(PDF, "haiku");
        verify(transcriptionService, times(1)).transcribe(PDF, "default-model");
        assertThat(seen).containsEntry("probe#1", 3).containsEntry("probe#2", 2).containsEntry("probe#3", 3);
        assertThat(run.slotChunkCounts()).containsEntry("probe#1", 3).containsEntry("probe#2", 2).containsEntry("probe#3", 3);
        assertThat(run.chunkCount()).isEqualTo(3);
        assertThat(run.transcribeModelId()).isEqualTo("default-model");
        assertThat(run.status()).isEqualTo(RunStatus.COMPLETED);
    }

    @Test
    void 분할_예외는_요청_스레드에서_그대로_전파되고_실행이_등록되지_않는다() {
        // given
        when(splitPreviewService.preview(MEMBER, "없음", null, null, null)).thenThrow(new ContentNotFoundException("없음"));

        // when & then
        assertThatThrownBy(() -> service(okPipeline).start(MEMBER, "없음", List.of("ok"), "model", Map.of()))
                .isInstanceOf(ContentNotFoundException.class);
        verify(fileStore, never()).save(any());
    }

    @Test
    void PDF는_분할_대신_텍스트_변환_청크로_파이프라인을_돌리고_청킹_오버라이드는_무시한다() {
        // given
        java.util.List<String> traced = new java.util.ArrayList<>();
        when(transcriptionService.transcribe(eq(PDF), any())).thenAnswer(invocation -> {
            traced.add(WorkbenchTraceContext.runId() + "/" + WorkbenchTraceContext.pipeline());
            return List.of(Chunk.of("1-4쪽"), Chunk.of("4-7쪽"), Chunk.of("7-9쪽"));
        });
        java.util.List<Integer> seenChunks = new java.util.ArrayList<>();
        QuizPipeline probe = new QuizPipeline() {
            @Override
            public String id() {
                return "probe";
            }

            @Override
            public PipelineResult run(List<Chunk> chunks, PipelineContext context) {
                seenChunks.add(chunks.size());
                return EMPTY;
            }
        };

        // when
        WorkbenchRun started = service(probe).start(MEMBER, PDF_FILE, List.of("probe"), "model", null, null,
                Map.of(), new SplitOptions(500, 3000, 150));
        WorkbenchRun run = registry.find(started.runId()).orElseThrow();

        // then — 텍스트 변환은 실행 id로 태깅되고(슬롯과 다른 키), 끝나면 청크 수가 갱신된다
        assertThat(seenChunks).containsExactly(3);
        assertThat(traced).containsExactly(run.runId() + "/transcribe");
        assertThat(WorkbenchTraceContext.runId()).isNull();
        assertThat(run.status()).isEqualTo(RunStatus.COMPLETED);
        assertThat(run.chunkCount()).isEqualTo(3);
        assertThat(run.split()).isNull();
        verify(splitPreviewService, never()).preview(any(), any(), any(), any(), any());
    }

    @Test
    void 텍스트_변환_모델을_지정하면_그_모델로_변환하고_실행에_기록한다_생략하면_서버_기본_모델이다() {
        // given
        when(transcriptionService.defaultModelId()).thenReturn("default-model");
        when(transcriptionService.transcribe(eq(PDF), any())).thenReturn(List.of(Chunk.of("1-4쪽")));
        List<RunSlot> slots = List.of(new RunSlot("ok", "ok", Map.of()));
        WorkbenchRunService service = service(okPipeline);

        // when
        WorkbenchRun chosen = service.startSlots(MEMBER, PDF_FILE, "model", null, null, null, null, slots, " haiku ");
        WorkbenchRun defaulted = service.startSlots(MEMBER, PDF_FILE, "model", null, null, null, null, slots, null);
        WorkbenchRun markdown = service.startSlots(MEMBER, FILE, "model", null, null, null, null, slots, "haiku");

        // then — md·txt 실행은 텍스트 변환을 안 하므로 기록하지 않는다
        verify(transcriptionService).transcribe(PDF, "haiku");
        verify(transcriptionService).transcribe(PDF, "default-model");
        assertThat(chosen.transcribeModelId()).isEqualTo("haiku");
        assertThat(defaulted.transcribeModelId()).isEqualTo("default-model");
        assertThat(markdown.transcribeModelId()).isNull();
    }

    @Test
    void PDF_텍스트_변환_실패는_실행을_FAILED로_만든다() {
        // given
        when(transcriptionService.transcribe(eq(PDF), any())).thenThrow(new IllegalStateException("텍스트 변환 모델 장애"));

        // when
        WorkbenchRun started = service(okPipeline).start(MEMBER, PDF_FILE, List.of("ok"), "model", Map.of());
        WorkbenchRun run = registry.find(started.runId()).orElseThrow();

        // then
        assertThat(run.status()).isEqualTo(RunStatus.FAILED);
        assertThat(run.error()).contains("텍스트 변환 모델 장애");
        assertThat(WorkbenchTraceContext.runId()).isNull();
    }

    @Test
    void 남의_PDF는_403_예외이고_텍스트_변환도_실행_등록도_하지_않는다() {
        assertThatThrownBy(() -> service(okPipeline).start("other", PDF_FILE, List.of("ok"), "model", Map.of()))
                .isInstanceOf(ContentAccessDeniedException.class);
        verify(transcriptionService, never()).transcribe(any(), any());
        verify(fileStore, never()).save(any());
    }

    @Test
    void 알_수_없는_파이프라인이나_빈_모델_ID는_400_예외다() {
        assertThatThrownBy(() -> service(okPipeline).start(MEMBER, FILE, List.of("ghost"), "model", Map.of()))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("ghost");
        assertThatThrownBy(() -> service(okPipeline).start(MEMBER, FILE, List.of(), "model", Map.of()))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void 한_파이프라인_실패가_다른_파이프라인을_막지_않고_실행은_완료된다() {
        // when — SyncTaskExecutor라 start가 돌아오면 오케스트레이션까지 끝나 있다
        WorkbenchRun started = service(okPipeline, failingPipeline)
                .start(MEMBER, FILE, List.of("ok", "boom"), "model", Map.of());
        WorkbenchRun run = registry.find(started.runId()).orElseThrow();

        // then
        assertThat(run.status()).isEqualTo(RunStatus.COMPLETED);
        assertThat(run.outcomes().get("ok").status()).isEqualTo(PipelineStatus.SUCCEEDED);
        assertThat(run.outcomes().get("boom").status()).isEqualTo(PipelineStatus.FAILED);
        assertThat(run.outcomes().get("boom").error()).contains("마진 초과");
        assertThat(run.chunkCount()).isEqualTo(2);
        assertThat(run.finishedAt()).isNotNull();
    }

    @Test
    void 공유_임베딩은_여러_파이프라인이_요청해도_한_번만_계산된다() {
        // given
        AtomicInteger calls = new AtomicInteger();
        QuizPipeline a = pipeline("a", ctx -> {
            ctx.chunkEmbeddings().get();
            ctx.chunkEmbeddings().get();
            calls.incrementAndGet();
            return EMPTY;
        });
        QuizPipeline b = pipeline("b", ctx -> {
            ctx.chunkEmbeddings().get();
            calls.incrementAndGet();
            return EMPTY;
        });

        // when
        service(a, b).start(MEMBER, FILE, List.of("a", "b"), "model", Map.of());

        // then
        assertThat(calls.get()).isEqualTo(2);
        verify(embeddingClient, times(1)).embedAll(anyList());
    }

    @Test
    void 임베딩을_안_쓰는_파이프라인만_있으면_임베딩을_계산하지_않는다() {
        // when
        service(okPipeline).start(MEMBER, FILE, List.of("ok"), "model", Map.of());

        // then
        verify(embeddingClient, never()).embedAll(anyList());
    }

    @Test
    void 파이프라인별_옵션과_예산이_컨텍스트로_전달된다() {
        // given
        QuizPipeline probe = pipeline("probe", ctx -> {
            assertThat(ctx.intOption("targetChars", 0)).isEqualTo(5000);
            assertThat(ctx.totalBudget()).isEqualTo(25);
            assertThat(ctx.summaryModelId()).isEqualTo("model");
            return EMPTY;
        });

        // when
        WorkbenchRun run = service(probe).start(MEMBER, FILE, List.of("probe"), "model",
                Map.of("probe", Map.of("targetChars", 5000), "other", Map.of("x", 1)));

        // then
        assertThat(registry.find(run.runId()).orElseThrow().outcomes().get("probe").status())
                .isEqualTo(PipelineStatus.SUCCEEDED);
    }

    @Test
    void 생성_모델은_컨텍스트로_전달되고_공백이면_서버_기본_생성_모델이다() {
        // "(기본)" 표시(/api/dev/config defaultGenerationModel = 운영 생성 모델 설정)와 실제 실행이 같아야 한다 (DEV-590)
        // given
        java.util.List<String> seen = new java.util.ArrayList<>();
        QuizPipeline probe = pipeline("probe", ctx -> {
            seen.add(ctx.generationModelId());
            return EMPTY;
        });
        WorkbenchRunService service = service(probe);

        // when
        service.start(MEMBER, FILE, List.of("probe"), "model", "gen-model", null, Map.of());
        service.start(MEMBER, FILE, List.of("probe"), "model", " ", null, Map.of());

        // then
        assertThat(seen).containsExactly("gen-model", "default-generation");
    }

    @Test
    void 완료_시_메트릭을_계산하고_파일로_저장한다() {
        // when
        WorkbenchRun started = service(okPipeline).start(MEMBER, FILE, List.of("ok"), "model", Map.of());
        WorkbenchRun run = registry.find(started.runId()).orElseThrow();

        // then
        assertThat(run.metrics()).containsKey("ok");
        verify(fileStore).save(any());
        assertThat(run.persistError()).isNull();
    }

    @Test
    void 파일_저장_실패는_persistError로_남고_상태는_COMPLETED다() {
        // given
        doThrow(new java.io.UncheckedIOException(new java.io.IOException("디스크 없음"))).when(fileStore).save(any());

        // when
        WorkbenchRun started = service(okPipeline).start(MEMBER, FILE, List.of("ok"), "model", Map.of());
        WorkbenchRun run = registry.find(started.runId()).orElseThrow();

        // then
        assertThat(run.status()).isEqualTo(RunStatus.COMPLETED);
        assertThat(run.persistError()).contains("디스크 없음");
    }

    @Test
    void 메트릭_계산_실패는_실행을_FAILED로_만들되_파이프라인_결과는_보존한다() {
        // given
        when(metricsService.compute(any())).thenThrow(new IllegalStateException("임베딩 장애"));

        // when
        WorkbenchRun started = service(okPipeline).start(MEMBER, FILE, List.of("ok"), "model", Map.of());
        WorkbenchRun run = registry.find(started.runId()).orElseThrow();

        // then
        assertThat(run.status()).isEqualTo(RunStatus.FAILED);
        assertThat(run.error()).contains("임베딩 장애");
        assertThat(run.outcomes().get("ok").status()).isEqualTo(PipelineStatus.SUCCEEDED);
    }

    @Test
    void 비용_불러오기는_파이프라인별로_합산해_저장하고_파일도_갱신한다() {
        // given
        WorkbenchRunService service = service(okPipeline);
        WorkbenchRun run = service.start(MEMBER, FILE, List.of("ok"), "model", Map.of());
        when(costSource.fetch(run.runId())).thenReturn(List.of(
                new kr.moondeuk.api.review.workbench.domain.TracedLlmCall("ok", "m", 100, 10, 0.5),
                new kr.moondeuk.api.review.workbench.domain.TracedLlmCall("ok", "m", 200, 20, 0.25)));

        // when
        WorkbenchRun updated = service.loadCosts(MEMBER, run.runId());

        // then
        assertThat(updated.costs().get("ok").llmCalls()).isEqualTo(2);
        assertThat(updated.costs().get("ok").promptTokens()).isEqualTo(300);
        assertThat(updated.costs().get("ok").costUsd()).isEqualTo(0.75);
        verify(fileStore, times(2)).save(any());
    }

    @Test
    void 비용_출처가_설정_문제로_실패하면_400_예외로_바꾼다() {
        WorkbenchRunService service = service(okPipeline);
        WorkbenchRun run = service.start(MEMBER, FILE, List.of("ok"), "model", Map.of());
        when(costSource.fetch(run.runId())).thenThrow(new IllegalStateException("트레이싱 꺼짐"));

        assertThatThrownBy(() -> service.loadCosts(MEMBER, run.runId()))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("트레이싱");
    }

    @Test
    void 파이프라인_실행_중에는_스레드에_run과_파이프라인이_심기고_끝나면_지워진다() {
        // given
        java.util.List<String> seen = new java.util.ArrayList<>();
        QuizPipeline probe = pipeline("probe", ctx -> {
            seen.add(WorkbenchTraceContext.runId() + "/" + WorkbenchTraceContext.pipeline());
            return EMPTY;
        });

        // when
        WorkbenchRun run = service(probe).start(MEMBER, FILE, List.of("probe"), "model", Map.of());

        // then
        assertThat(seen).containsExactly(run.runId() + "/probe");
        assertThat(WorkbenchTraceContext.runId()).isNull();
    }

    @Test
    void 조회는_소유자만_가능하고_없는_실행은_404_예외다() {
        // given
        WorkbenchRunService service = service(okPipeline);
        WorkbenchRun run = service.start(MEMBER, FILE, List.of("ok"), "model", Map.of());

        // when & then
        assertThat(service.get(MEMBER, run.runId()).runId()).isEqualTo(run.runId());
        assertThatThrownBy(() -> service.get("other", run.runId()))
                .isInstanceOf(WorkbenchRunAccessDeniedException.class);
        assertThatThrownBy(() -> service.get(MEMBER, "ghost"))
                .isInstanceOf(WorkbenchRunNotFoundException.class);
    }

    @Test
    void 청킹_오버라이드는_분할에_전달되고_실행에_기록된다() {
        // given
        SplitOptions split = new SplitOptions(500, 3000, 150);
        when(splitPreviewService.preview(MEMBER, FILE, 500, 3000, 150)).thenReturn(CHUNKS);

        // when
        WorkbenchRun run = service(okPipeline).start(MEMBER, FILE, List.of("ok"), "model", null, null, Map.of(), split);

        // then
        verify(splitPreviewService).preview(MEMBER, FILE, 500, 3000, 150);
        assertThat(registry.find(run.runId()).orElseThrow().split()).isEqualTo(split);
    }

    @Test
    void 실행_메모는_공백을_다듬어_기록되고_비면_null이다() {
        WorkbenchRun labeled = service(okPipeline).start(MEMBER, FILE, List.of("ok"), "model", null, null, Map.of(),
                null, "  레시피 재현 1회차  ");
        WorkbenchRun blank = service(okPipeline).start(MEMBER, FILE, List.of("ok"), "model", null, null, Map.of(),
                null, "   ");

        assertThat(labeled.label()).isEqualTo("레시피 재현 1회차");
        assertThat(blank.label()).isNull();
    }

    @Test
    void 같은_파이프라인을_다른_옵션의_슬롯으로_여러_번_실행하고_키로_구분한다() {
        // given — probe가 받은 옵션을 기록
        java.util.List<Object> seen = new java.util.ArrayList<>();
        QuizPipeline probe = pipeline("probe", ctx -> {
            seen.add(ctx.stringOption("mode", "none"));
            return EMPTY;
        });

        // when
        WorkbenchRun run = service(probe, okPipeline).startSlots(MEMBER, FILE, "model", null, null, null, null,
                List.of(new RunSlot(null, "probe", Map.of("mode", "a")),
                        new RunSlot(null, "ok", Map.of()),
                        new RunSlot(null, "probe", Map.of("mode", "b"))));

        // then
        WorkbenchRun stored = registry.find(run.runId()).orElseThrow();
        assertThat(stored.pipelineIds()).containsExactly("probe#1", "ok", "probe#2");
        assertThat(stored.slots()).extracting(RunSlot::pipeline).containsExactly("probe", "ok", "probe");
        assertThat(stored.outcomes().keySet()).containsExactly("probe#1", "ok", "probe#2");
        assertThat(stored.outcomes().values()).allSatisfy(o -> assertThat(o.status()).isEqualTo(PipelineStatus.SUCCEEDED));
        assertThat(seen).containsExactlyInAnyOrder("a", "b");
    }

    @Test
    void 슬롯은_최대_4개이고_모르는_파이프라인은_거부한다() {
        List<RunSlot> five = java.util.Collections.nCopies(5, new RunSlot(null, "ok", Map.of()));
        assertThatThrownBy(() -> service(okPipeline).startSlots(MEMBER, FILE, "model", null, null, null, null, five))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("최대 4");
        assertThatThrownBy(() -> service(okPipeline).startSlots(MEMBER, FILE, "model", null, null, null, null,
                List.of(new RunSlot(null, "ghost", Map.of()))))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("알 수 없는 파이프라인");
        assertThatThrownBy(() -> service(okPipeline).startSlots(MEMBER, FILE, "model", null, null, null, null,
                List.of()))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void 메모리에_없는_실행은_저장_파일에서_되살려_등록하고_소유자가_없는_파일은_없는_것으로_본다() {
        // given — 레지스트리는 비어 있고 파일 저장소에만 있는 실행
        WorkbenchRunService service = service(pipeline("one", ctx -> new PipelineResult(List.of(), List.of(), List.of(), Map.of())));
        WorkbenchRun saved = WorkbenchRun.start("old-run", MEMBER, FILE, "model", List.of("one"), 1,
                java.time.Instant.parse("2026-10-14T00:00:00Z"));
        when(fileStore.load("old-run")).thenReturn(java.util.Optional.of(saved));
        when(fileStore.load("no-owner")).thenReturn(java.util.Optional.of(
                new WorkbenchRun("no-owner", null, FILE, "model", List.of(), List.of(), 0, Map.of(), null, null, null,
                        kr.moondeuk.api.review.workbench.domain.RunStatus.COMPLETED, Map.of(), Map.of(), Map.of(),
                        Map.of(), java.time.Instant.EPOCH, null, null, null)));

        // when
        WorkbenchRun loaded = service.get(MEMBER, "old-run");

        // then — 되살린 실행은 레지스트리에 등록돼 다음 조회는 파일을 다시 읽지 않는다. 다른 회원·소유자 없는 파일은 거부
        assertThat(loaded.runId()).isEqualTo("old-run");
        assertThat(registry.find("old-run")).isPresent();
        service.get(MEMBER, "old-run");
        verify(fileStore, times(1)).load("old-run");
        assertThatThrownBy(() -> service.get("other", "old-run")).isInstanceOf(WorkbenchRunAccessDeniedException.class);
        assertThatThrownBy(() -> service.get(MEMBER, "no-owner")).isInstanceOf(WorkbenchRunNotFoundException.class);
        assertThatThrownBy(() -> service.get(MEMBER, "ghost")).isInstanceOf(WorkbenchRunNotFoundException.class);
    }

    @Test
    void 채점은_실행에_있는_슬롯_문항만_받아_저장하고_파일에도_남긴다() {
        // given — ok 파이프라인이 문항 2개를 낸다
        QuizPipeline two = pipeline("two", ctx -> new PipelineResult(
                List.of(new PipelineResult.GeneratedQuiz("q1", "a", List.of("a", "b", "c", "d"), null),
                        new PipelineResult.GeneratedQuiz("q2", "a", List.of("a", "b", "c", "d"), null)),
                List.of(), List.of(), Map.of()));
        WorkbenchRunService service = service(two);
        WorkbenchRun run = service.start(MEMBER, FILE, List.of("two"), "model", Map.of());

        // when
        WorkbenchRun graded = service.grade(MEMBER, run.runId(), Map.of("two", Map.of("0", "PASS", "1", "MISMATCH")));

        // then — MISMATCH(개념 불일치)도 PASS·FAIL 과 같이 저장되는 판정값
        assertThat(graded.grades().get("two")).containsEntry("0", "PASS").containsEntry("1", "MISMATCH");
        assertThat(registry.find(run.runId()).orElseThrow().grades()).isEqualTo(graded.grades());
        verify(fileStore, times(2)).save(any());
        // 없는 슬롯·범위 밖 인덱스·PASS/FAIL 외 값은 거부
        assertThatThrownBy(() -> service.grade(MEMBER, run.runId(), Map.of("ghost", Map.of("0", "PASS"))))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.grade(MEMBER, run.runId(), Map.of("two", Map.of("5", "PASS"))))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.grade(MEMBER, run.runId(), Map.of("two", Map.of("0", "MAYBE"))))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.grade("other", run.runId(), Map.of()))
                .isInstanceOf(WorkbenchRunAccessDeniedException.class);
    }

    @Test
    void 제거_문항은_r_인덱스_키로_잘못_제거_라벨만_받는다() {
        // given — 유지 문항 1개, 제거 문항 1개(meta.removedQuizzes)
        QuizPipeline verified = pipeline("verified", ctx -> new PipelineResult(
                List.of(new PipelineResult.GeneratedQuiz("q1", "a", List.of("a", "b", "c", "d"), null)),
                List.of(), List.of(), Map.of("removedQuizzes", List.of(Map.of("index", 1, "question", "q2")))));
        WorkbenchRunService service = service(verified);
        WorkbenchRun run = service.start(MEMBER, FILE, List.of("verified"), "model", Map.of());

        // when
        WorkbenchRun graded = service.grade(MEMBER, run.runId(),
                Map.of("verified", Map.of("0", "PASS", "r0", "WRONG_REMOVAL")));

        // then — 제거 문항 라벨은 removedQuizzes 범위 안에서 WRONG_REMOVAL 만, 유지 문항 키에는 못 쓴다
        assertThat(graded.grades().get("verified")).containsEntry("0", "PASS").containsEntry("r0", "WRONG_REMOVAL");
        assertThatThrownBy(() -> service.grade(MEMBER, run.runId(), Map.of("verified", Map.of("r1", "WRONG_REMOVAL"))))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.grade(MEMBER, run.runId(), Map.of("verified", Map.of("r0", "PASS"))))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.grade(MEMBER, run.runId(), Map.of("verified", Map.of("0", "WRONG_REMOVAL"))))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void 청킹_오버라이드가_없으면_기본값으로_분할한다() {
        WorkbenchRun run = service(okPipeline).start(MEMBER, FILE, List.of("ok"), "model", null, null, Map.of(), null);

        verify(splitPreviewService).preview(MEMBER, FILE, null, null, null);
        assertThat(run.split()).isNull();
    }
}
