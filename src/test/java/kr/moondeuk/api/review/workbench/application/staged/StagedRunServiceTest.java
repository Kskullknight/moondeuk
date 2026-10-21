package kr.moondeuk.api.review.workbench.application.staged;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.core.task.SyncTaskExecutor;

import kr.moondeuk.api.support.TrackPromptsSupport;
import kr.moondeuk.api.review.topic.domain.KnowledgeType;
import kr.moondeuk.api.review.generation.application.staged.ConceptStage;
import kr.moondeuk.api.review.generation.application.staged.GenerateStage;
import kr.moondeuk.api.review.generation.application.staged.FilterStage;
import kr.moondeuk.api.review.generation.application.staged.TranscribeStage;
import kr.moondeuk.api.review.generation.application.staged.RouteStage;
import kr.moondeuk.api.review.generation.application.staged.StagedChunkRunner;
import kr.moondeuk.api.review.generation.application.staged.StagedModels;
import kr.moondeuk.api.review.generation.application.staged.StagedOptions;
import kr.moondeuk.api.review.generation.application.staged.StagedPrompts;
import kr.moondeuk.api.content.domain.Content;
import kr.moondeuk.api.content.domain.FileType;
import kr.moondeuk.api.content.repository.ContentRepository;
import kr.moondeuk.api.review.generation.application.dto.LlmCallRecord;
import kr.moondeuk.api.review.generation.exception.ContentAccessDeniedException;
import kr.moondeuk.api.review.generation.exception.ContentNotFoundException;
import kr.moondeuk.api.review.generation.exception.QuizJsonParseException;
import kr.moondeuk.api.review.generation.exception.TranscriptionEmptyException;
import kr.moondeuk.api.review.generation.infrastructure.ai.EmbeddingClient;
import kr.moondeuk.api.review.workbench.application.WorkbenchTraceContext;
import kr.moondeuk.api.review.generation.application.sentence.SentenceChunker;
import kr.moondeuk.api.review.workbench.application.staged.StagedRunService.StartStagedRun;
import kr.moondeuk.api.review.generation.domain.staged.ChunkOutcome;
import kr.moondeuk.api.review.generation.domain.staged.ChunkOutcome.ChunkStatus;
import kr.moondeuk.api.review.generation.domain.staged.ChunkOutcome.Concept;
import kr.moondeuk.api.review.generation.domain.staged.ChunkOutcome.FilterVerdict;
import kr.moondeuk.api.review.generation.domain.staged.ChunkOutcome.GeneratedQuiz;
import kr.moondeuk.api.review.workbench.domain.staged.StagedRun;
import kr.moondeuk.api.review.workbench.domain.staged.StagedRun.FinalQuiz;
import kr.moondeuk.api.review.workbench.domain.staged.StagedRun.Settings;
import kr.moondeuk.api.review.workbench.domain.staged.StagedRun.StagedStatus;
import kr.moondeuk.api.review.workbench.domain.staged.StagedRun.Summary;
import kr.moondeuk.api.review.generation.domain.staged.StagedTranscription;
import kr.moondeuk.api.review.generation.domain.staged.StagedTranscription.Window;
import kr.moondeuk.api.review.workbench.exception.WorkbenchRunAccessDeniedException;
import kr.moondeuk.api.review.workbench.exception.WorkbenchRunNotFoundException;
import kr.moondeuk.api.review.workbench.infrastructure.StagedRunFileStore;
import kr.moondeuk.api.support.StagedPromptsSupport;

// 단계 파이프라인 오케스트레이션 — 전사 → 문장 청킹(실물 SentenceChunker, 가짜 임베딩) → 청크별 개념·생성·필터(목) → 통과 문항 합산.
// 실행기는 동기라 start 가 돌아오면 완료돼 있다. 청크 단계 실패는 그 청크만 FAILED, 전사 실패는 run FAILED.
class StagedRunServiceTest {

    private static final String MEMBER = "m";
    private static final Content PDF = Content.create("pdf-1", MEMBER, "강의.pdf", FileType.PDF, 1024L, "s3://pdf");
    private static final Content MD = Content.create("md-1", MEMBER, "노트.md", FileType.MD, 10L, "s3://md");
    private static final Content OTHERS = Content.create("pdf-2", "other", "남의.pdf", FileType.PDF, 10L, "s3://o");
    private static final Instant NOW = Instant.parse("2026-10-15T00:00:00Z");
    private static final float[] X = {1f, 0f};
    private static final float[] Y = {0f, 1f};
    // 문장 4개 — 앞 둘(X)·뒤 둘(Y) 사이에서 의미가 바뀐다 → 50 백분위 임계로 청크 2개
    private static final String TRANSCRIPT = "프로세스 설명 하나. 프로세스 설명 둘. 스레드 설명 하나. 스레드 설명 둘.";
    private static final StagedOptions OPTIONS = StagedOptions.of(5, 1, 50.0, 1000, 1, 1, 1, 3, 2, null);
    private static final LlmCallRecord CALL = new LlmCallRecord("x", 1, "m", 1, 1, 1L);

    private ContentRepository contentRepository;
    private TranscribeStage transcribeStage;
    private ConceptStage conceptStage;
    private GenerateStage generateStage;
    private FilterStage filterStage;
    private StagedRunFileStore fileStore;
    private EmbeddingClient embeddingClient;
    private StagedRunRegistry registry;
    private StagedRunService service;
    private RouteStage routeStage;

    @BeforeEach
    void setUp() {
        contentRepository = mock(ContentRepository.class);
        transcribeStage = mock(TranscribeStage.class);
        conceptStage = mock(ConceptStage.class);
        generateStage = mock(GenerateStage.class);
        filterStage = mock(FilterStage.class);
        routeStage = mock(RouteStage.class);
        fileStore = mock(StagedRunFileStore.class);
        embeddingClient = mock(EmbeddingClient.class);
        registry = new StagedRunRegistry();
        service = new StagedRunService(contentRepository, transcribeStage, new SentenceChunker(embeddingClient),
                new StagedChunkRunner(conceptStage, generateStage, filterStage, routeStage), registry, fileStore,
                StagedPromptsSupport.realDefaults(), TrackPromptsSupport.realDefaults(),
                new SyncTaskExecutor(), Clock.fixed(NOW, ZoneOffset.UTC), "default-m");
        when(contentRepository.findById("pdf-1")).thenReturn(Optional.of(PDF));
        when(contentRepository.findById("md-1")).thenReturn(Optional.of(MD));
        when(contentRepository.findById("pdf-2")).thenReturn(Optional.of(OTHERS));
        when(contentRepository.findById("missing")).thenReturn(Optional.empty());
        when(embeddingClient.embedAll(anyList())).thenReturn(List.of(X, X, Y, Y));
        when(transcribeStage.run(any(), any(), any(), anyString())).thenReturn(new StagedTranscription(
                List.of(new Window(1, 5, TRANSCRIPT.length(), false, 1L)), TRANSCRIPT, TRANSCRIPT.length(), 1L,
                List.of(CALL)));
    }

    private static GeneratedQuiz quiz(String question) {
        return new GeneratedQuiz(question, "정답", List.of("정답", "오답1", "오답2", "오답3"), 1, false);
    }

    private static ConceptStage.Result concepts(String name) {
        return new ConceptStage.Result("제목 " + name, "목표 " + name, List.of(new Concept(1, name, "정의")), CALL);
    }

    private static StartStagedRun command(StagedPrompts prompts, StagedModels models) {
        return new StartStagedRun("pdf-1", "라벨", OPTIONS, models, prompts);
    }

    // 청크 1: 개념 TCP, 생성 q1·q2(dropped 1), 필터 q1 keep·q2 drop / 청크 2: 개념 UDP, 생성 q3, 필터 keep
    private void stubHappyPath() {
        when(conceptStage.run(anyString(), any(), anyString(), any(), anyInt()))
                .thenAnswer(inv -> concepts(inv.getArgument(4, Integer.class) == 1 ? "TCP" : "UDP"));
        when(generateStage.run(anyString(), anyList(), any(), anyString(), anyInt(), anyInt()))
                .thenAnswer(inv -> inv.getArgument(5, Integer.class) == 1
                        ? new GenerateStage.Result(List.of(quiz("q1"), quiz("q2")), 1, CALL)
                        : new GenerateStage.Result(List.of(quiz("q3")), 0, CALL));
        when(filterStage.run(anyString(), anyList(), anyList(), any(), anyString(), anyInt(), any(), any(), any()))
                .thenAnswer(inv -> inv.getArgument(5, Integer.class) == 1
                        ? new FilterStage.Result(List.of(new FilterVerdict(1, true, "ok", null),
                                new FilterVerdict(2, false, "A5", null)), CALL)
                        : new FilterStage.Result(List.of(new FilterVerdict(1, true, "ok", null)), CALL));
    }

    @Nested
    class 정상_흐름 {

        @Test
        void router_옵션을_켜면_청크_결과에_트랙과_사유가_실린다() {
            // given
            stubHappyPath();
            when(routeStage.run(anyString(), anyString(), anyString(), anyString(), anyInt()))
                    .thenReturn(new RouteStage.Result(KnowledgeType.RULE, "규정 위주", false, List.of(CALL)));

            // when
            StagedRun started = service.start(MEMBER, new StartStagedRun("pdf-1", "라벨", OPTIONS, null, null, true));
            StagedRun run = service.get(MEMBER, started.runId());

            // then
            assertThat(run.settings().router()).isTrue();
            assertThat(run.chunks()).extracting(ChunkOutcome::knowledgeType).containsOnly(KnowledgeType.RULE);
            assertThat(run.chunks()).extracting(ChunkOutcome::routeReason).containsOnly("규정 위주");
        }

        @Test
        void router_옵션을_생략하면_route를_부르지_않는다() {
            // given
            stubHappyPath();

            // when
            StagedRun started = service.start(MEMBER, command(null, null));
            StagedRun run = service.get(MEMBER, started.runId());

            // then
            verifyNoInteractions(routeStage);
            assertThat(run.settings().router()).isFalse();
            assertThat(run.chunks()).extracting(ChunkOutcome::knowledgeType).containsOnlyNulls();
        }

        @Test
        void 시작은_RUNNING_run_을_돌려주고_동기_실행기에선_완료까지_간다() {
            // given
            stubHappyPath();
            StagedPrompts prompts = new StagedPrompts(null, "페이지 {n}장", null, null, null, null, null, null);
            StagedModels models = new StagedModels(null, "", "custom-g", null);

            // when
            StagedRun started = service.start(MEMBER, command(prompts, models));
            StagedRun run = service.get(MEMBER, started.runId());

            // then — 시작 스냅샷은 RUNNING, 조회는 완료
            assertThat(started.status()).isEqualTo(StagedStatus.RUNNING);
            assertThat(run.status()).isEqualTo(StagedStatus.COMPLETED);
            assertThat(run.finishedAt()).isEqualTo(NOW);
            assertThat(run.transcription().text()).isEqualTo(TRANSCRIPT);
            assertThat(run.chunking().sentenceCount()).isEqualTo(4);
            assertThat(run.chunking().chunks()).hasSize(2);
            assertThat(run.chunking().chunks().get(0).text()).isEqualTo("프로세스 설명 하나.\n프로세스 설명 둘.");
            assertThat(run.chunks()).extracting(ChunkOutcome::status).containsOnly(ChunkStatus.COMPLETED);
            assertThat(run.chunks().get(0).learningGoal()).isEqualTo("목표 TCP");
            assertThat(run.chunks().get(0).calls()).hasSize(3);
            assertThat(run.quizzes()).extracting(FinalQuiz::chunkIndex, FinalQuiz::question, FinalQuiz::conceptName)
                    .containsExactly(org.assertj.core.groups.Tuple.tuple(1, "q1", "TCP"),
                            org.assertj.core.groups.Tuple.tuple(2, "q3", "UDP"));
            assertThat(run.summary()).isEqualTo(new Summary(2, 2, 0, 0, 3, 2, 1, 1, 0, 0));
            verify(fileStore, times(1)).save(any());

            // then — 설정 echo: 프롬프트는 빈 항목만 기본으로, 모델은 resolve 적용
            Settings settings = run.settings();
            assertThat(settings.options()).isEqualTo(OPTIONS);
            assertThat(settings.prompts().transcribeUser()).isEqualTo("페이지 {n}장");
            assertThat(settings.prompts().conceptUser()).contains("{document}");
            assertThat(settings.models()).isEqualTo(new StagedModels("default-m", "default-m", "custom-g", "default-m",
                    "default-m"));
            verify(transcribeStage).run(eq(PDF), eq(OPTIONS), eq(settings.prompts()), eq("default-m"));
            verify(generateStage).run(eq("프로세스 설명 하나.\n프로세스 설명 둘."), anyList(), eq(settings.prompts()),
                    eq("custom-g"), eq(2), eq(1));
        }

        @Test
        void 청크가_끝날_때마다_레지스트리에_반영돼_진행_중_조회가_가능하다() {
            // given — 청크 2의 필터 시점에 레지스트리를 들여다본다(트레이스 컨텍스트의 runId 로)
            stubHappyPath();
            AtomicReference<StagedRun> snapshot = new AtomicReference<>();
            AtomicReference<String> traceKey = new AtomicReference<>();
            when(filterStage.run(anyString(), anyList(), anyList(), any(), anyString(), eq(2), any(), any(), any())).thenAnswer(inv -> {
                snapshot.set(registry.find(WorkbenchTraceContext.runId()).orElseThrow());
                traceKey.set(WorkbenchTraceContext.pipeline());
                return new FilterStage.Result(List.of(new FilterVerdict(1, true, "ok", null)), CALL);
            });

            // when
            service.start(MEMBER, command(null, null));

            // then — 청크 1은 이미 COMPLETED, 청크 2는 아직 RUNNING, run 은 RUNNING
            assertThat(snapshot.get().status()).isEqualTo(StagedStatus.RUNNING);
            assertThat(snapshot.get().chunks().get(0).status()).isEqualTo(ChunkStatus.COMPLETED);
            assertThat(snapshot.get().chunks().get(1).status()).isEqualTo(ChunkStatus.RUNNING);
            assertThat(traceKey.get()).isEqualTo("chunk-2");
        }
    }

    @Nested
    class 부분_실패 {

        @Test
        void 청크_하나의_생성_실패는_그_청크만_FAILED_로_격리한다() {
            // given
            stubHappyPath();
            when(generateStage.run(anyString(), anyList(), any(), anyString(), anyInt(), eq(2)))
                    .thenThrow(new QuizJsonParseException("syntax", null));

            // when
            StagedRun run = service.get(MEMBER, service.start(MEMBER, command(null, null)).runId());

            // then — 실패 청크는 그때까지의 개념·호출을 유지, 나머지는 계속, run 은 COMPLETED
            assertThat(run.status()).isEqualTo(StagedStatus.COMPLETED);
            assertThat(run.chunks().get(0).status()).isEqualTo(ChunkStatus.COMPLETED);
            ChunkOutcome failed = run.chunks().get(1);
            assertThat(failed.status()).isEqualTo(ChunkStatus.FAILED);
            assertThat(failed.stage()).isEqualTo("generate");
            assertThat(failed.error()).contains("QuizJsonParseException").contains("syntax");
            assertThat(failed.concepts()).extracting(Concept::name).containsExactly("UDP");
            assertThat(failed.calls()).hasSize(1);
            assertThat(run.quizzes()).extracting(FinalQuiz::question).containsExactly("q1");
            assertThat(run.summary()).isEqualTo(new Summary(2, 1, 1, 0, 2, 1, 1, 1, 0, 0));
            verify(filterStage, never()).run(anyString(), anyList(), anyList(), any(), anyString(), eq(2), any());
        }

        @Test
        void 개념이_없는_청크는_SKIPPED_이고_생성_필터를_호출하지_않는다() {
            // given
            when(conceptStage.run(anyString(), any(), anyString(), any(), anyInt()))
                    .thenReturn(new ConceptStage.Result("", "빈 목표", List.of(), CALL));

            // when
            StagedRun run = service.get(MEMBER, service.start(MEMBER, command(null, null)).runId());

            // then
            assertThat(run.status()).isEqualTo(StagedStatus.COMPLETED);
            assertThat(run.chunks()).extracting(ChunkOutcome::status).containsOnly(ChunkStatus.SKIPPED);
            assertThat(run.chunks().get(0).learningGoal()).isEqualTo("빈 목표");
            assertThat(run.chunks().get(0).calls()).hasSize(1);
            assertThat(run.summary()).isEqualTo(new Summary(2, 0, 0, 2, 0, 0, 0, 0, 0, 0));
            verify(generateStage, never()).run(anyString(), anyList(), any(), anyString(), anyInt(), anyInt());
            verify(filterStage, never()).run(anyString(), anyList(), anyList(), any(), anyString(), anyInt(), any());
        }

        @Test
        void 전사_실패는_run_FAILED() {
            // given
            when(transcribeStage.run(any(), any(), any(), anyString())).thenThrow(new TranscriptionEmptyException());

            // when
            StagedRun run = service.get(MEMBER, service.start(MEMBER, command(null, null)).runId());

            // then — 실패도 파일에 남긴다
            assertThat(run.status()).isEqualTo(StagedStatus.FAILED);
            assertThat(run.error()).contains("TranscriptionEmptyException");
            assertThat(run.transcription()).isNull();
            assertThat(run.chunks()).isEmpty();
            verify(fileStore, times(1)).save(any());
            verifyNoInteractions(conceptStage);
        }

        @Test
        void 파일_저장_실패는_persistError_로_남기고_결과는_유지한다() {
            // given
            stubHappyPath();
            when(fileStore.save(any())).thenThrow(new java.io.UncheckedIOException("disk",
                    new java.io.IOException("full")));

            // when
            StagedRun run = service.get(MEMBER, service.start(MEMBER, command(null, null)).runId());

            // then
            assertThat(run.status()).isEqualTo(StagedStatus.COMPLETED);
            assertThat(run.persistError()).contains("disk");
            assertThat(run.quizzes()).hasSize(2);
        }
    }

    @Nested
    class 검증과_조회 {

        @Test
        void 지원하지_않는_형식_남의_파일_없는_파일은_run_을_만들지_않고_예외() {
            // when & then
            assertThatThrownBy(() -> service.start(MEMBER, new StartStagedRun("md-1", null, null, null, null)))
                    .isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> service.start(MEMBER, new StartStagedRun("pdf-2", null, null, null, null)))
                    .isInstanceOf(ContentAccessDeniedException.class);
            assertThatThrownBy(() -> service.start(MEMBER, new StartStagedRun("missing", null, null, null, null)))
                    .isInstanceOf(ContentNotFoundException.class);
            assertThatThrownBy(() -> service.start(MEMBER, new StartStagedRun(" ", null, null, null, null)))
                    .isInstanceOf(IllegalArgumentException.class);
            verifyNoInteractions(transcribeStage, fileStore);
        }

        @Test
        void 메모리에_없으면_파일에서_되살리고_소유자가_아니면_403() {
            // given — 레지스트리는 비어 있고 파일에는 other 소유의 실행
            Settings settings = new Settings(OPTIONS, new StagedModels("t", "c", "g", "f"),
                    StagedPromptsSupport.realDefaults().defaults());
            StagedRun saved = StagedRun.start("old-run", "other", "pdf-2", null, settings, NOW).completed(NOW);
            when(fileStore.load("old-run")).thenReturn(Optional.of(saved));

            // when & then — 소유자가 아니면 403
            assertThatThrownBy(() -> service.get(MEMBER, "old-run")).isInstanceOf(WorkbenchRunAccessDeniedException.class);

            // when — 소유자는 되살린 실행을 받는다. 되살린 실행은 첫 로드 때 등록돼(소유 검사 전) 이후 조회는 파일을 다시 읽지 않는다
            StagedRun first = service.get("other", "old-run");
            StagedRun second = service.get("other", "old-run");

            // then
            assertThat(first).isEqualTo(saved);
            assertThat(second).isEqualTo(saved);
            assertThat(registry.find("old-run")).contains(saved);
            verify(fileStore, times(1)).load("old-run");
        }

        @Test
        void 없는_실행은_404() {
            // given
            when(fileStore.load("nope")).thenReturn(Optional.empty());

            // when & then
            assertThatThrownBy(() -> service.get(MEMBER, "nope")).isInstanceOf(WorkbenchRunNotFoundException.class);
        }

        @Test
        void 기본값_조회() {
            // given & when & then
            assertThat(service.defaultOptions()).isEqualTo(StagedOptions.defaults());
            assertThat(service.defaultModels()).isEqualTo(new StagedModels("default-m", "default-m", "default-m", "default-m",
                    "default-m"));
            assertThat(service.promptDefaults().defaults().transcribeUser()).contains("{n}");
        }
    }
}
