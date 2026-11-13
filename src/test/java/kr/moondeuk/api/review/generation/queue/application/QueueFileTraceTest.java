package kr.moondeuk.api.review.generation.queue.application;

import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.api.trace.Tracer;
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;
import kr.moondeuk.api.content.domain.Content;
import kr.moondeuk.api.content.repository.ContentRepository;
import kr.moondeuk.api.review.generation.domain.QuizGenerationJob;
import kr.moondeuk.api.review.generation.infrastructure.ai.PinnedSpanIds;
import kr.moondeuk.api.review.generation.repository.QuizGenerationJobRepository;
import kr.moondeuk.api.shared.infrastructure.queue.TaskEnvelope;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

// 큐 파이프라인(DEV-694)에서 파일 하나의 메시지들이 서로 다른 워커·스레드·태스크에서 처리돼도 Langfuse 트레이스 하나로 모이게 한다(DEV-703).
// trace id 를 (jobId, fileId) 에서 결정론적으로 만들고, 메시지마다 단계 스팬을 그 합성 부모 아래에 연다 — LlmFileTrace(DEV-583)의 큐 버전.
class QueueFileTraceTest {

    private static final String JOB = "8f2c6b1e-4d3a-4e2f-9a7b-0c1d2e3f4a5b";
    private static final String FILE = "a04480ec-a710-4c7d-84d5-da94c8a2cdc0";

    private final InMemorySpanExporter exporter = InMemorySpanExporter.create();
    private final Tracer tracer = SdkTracerProvider.builder()
            .setIdGenerator(PinnedSpanIds.idGenerator())
            .addSpanProcessor(SimpleSpanProcessor.create(exporter))
            .build()
            .get("test");
    private final QuizGenerationJobRepository jobs = mock(QuizGenerationJobRepository.class);
    private final ContentRepository contents = mock(ContentRepository.class);
    private final QueueFileTrace fileTrace = new QueueFileTrace(tracer, jobs, contents);

    private static TaskEnvelope envelope(String queue, String jobId, String fileId, String unitId, int receiveCount) {
        return new TaskEnvelope(queue, "msg-" + queue, new QueueMessage(jobId, fileId, unitId).toJson(), receiveCount);
    }

    private SpanData span(String name) {
        return exporter.getFinishedSpanItems().stream()
                .filter(s -> s.getName().equals(name))
                .findFirst()
                .orElseThrow();
    }

    private static String attr(SpanData span, String key) {
        return span.getAttributes().get(AttributeKey.stringKey(key));
    }

    // LLM 클라이언트처럼 현재 컨텍스트에서 스팬을 하나 열고 닫는다
    private void llmCall(String name) {
        tracer.spanBuilder(name).startSpan().end();
    }

    private static void pause() {
        try {
            Thread.sleep(5);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private void jobOf(String memberId) {
        QuizGenerationJob job = mock(QuizGenerationJob.class);
        when(job.getMemberId()).thenReturn(memberId);
        when(jobs.findById(JOB)).thenReturn(Optional.of(job));
    }

    private void fileOf(Integer llmInputTokens) {
        Content content = mock(Content.class);
        when(content.getLlmInputTokens()).thenReturn(llmInputTokens);
        when(contents.findById(FILE)).thenReturn(Optional.of(content));
    }

    @Nested
    class 트레이스_묶기 {

        @Test
        void 같은_잡_같은_파일의_메시지들은_큐가_달라도_같은_트레이스에_놓인다() {
            // given — 전사 창 하나와 생성 묶음 하나, 서로 다른 큐·단위·재전달 횟수
            jobOf("member-1");

            // when
            fileTrace.inFileTrace(GenerationQueues.TRANSCRIBE_WINDOW, envelope(GenerationQueues.TRANSCRIBE_WINDOW, JOB, FILE, "w-1", 1),
                    () -> llmCall("chat transcribe"));
            fileTrace.inFileTrace(GenerationQueues.GENERATE, envelope(GenerationQueues.GENERATE, JOB, FILE, "b-1", 2),
                    () -> llmCall("chat generate"));

            // then
            SpanData transcribe = span("queue.transcribe-window");
            SpanData generate = span("queue.generate");
            assertThat(generate.getTraceId()).isEqualTo(transcribe.getTraceId());
            assertThat(transcribe.getParentSpanContext().isRemote()).isTrue();
            assertThat(transcribe.getTraceId()).isEqualTo(QueueFileTrace.traceId(JOB, FILE));
        }

        @Test
        void 단계_스팬_안의_LLM_스팬은_단계_스팬의_자식이_된다() {
            // given
            jobOf("member-1");

            // when
            fileTrace.inFileTrace(GenerationQueues.CONCEPT, envelope(GenerationQueues.CONCEPT, JOB, FILE, "c-1", 1), () -> {
                llmCall("chat route");
                llmCall("chat concepts");
            });

            // then
            SpanData stage = span("queue.concept");
            for (String name : new String[] {"chat route", "chat concepts"}) {
                SpanData child = span(name);
                assertThat(child.getTraceId()).isEqualTo(stage.getTraceId());
                assertThat(child.getParentSpanId()).isEqualTo(stage.getSpanId());
            }
        }

        @Test
        void 같은_파일이라도_잡이_다르면_트레이스가_다르다() {
            // given — 같은 파일을 다른 잡에서 다시 생성해도 트레이스가 섞이지 않아야 한다
            String otherJob = "0b9e8d7c-6b5a-4f3e-8d2c-1b0a9f8e7d6c";

            // when
            fileTrace.inFileTrace(GenerationQueues.CONCEPT, envelope(GenerationQueues.CONCEPT, JOB, FILE, "c-1", 1), () -> { });
            fileTrace.inFileTrace(GenerationQueues.GENERATE, envelope(GenerationQueues.GENERATE, otherJob, FILE, "b-1", 1), () -> { });

            // then
            assertThat(span("queue.concept").getTraceId()).isNotEqualTo(span("queue.generate").getTraceId());
        }

        @Test
        void 바깥에_현재_스팬이_있어도_단계_스팬은_파일_트레이스에_붙는다() {
            // given — 폴러·실행기가 다른 스팬을 열어 둔 경우에도 파일 트레이스가 우선한다
            io.opentelemetry.api.trace.Span outer = tracer.spanBuilder("outer").startSpan();

            // when
            try (io.opentelemetry.context.Scope ignored = outer.makeCurrent()) {
                fileTrace.inFileTrace(GenerationQueues.FILTER, envelope(GenerationQueues.FILTER, JOB, FILE, "b-1", 1), () -> { });
            }
            outer.end();

            // then
            assertThat(span("queue.filter").getTraceId()).isEqualTo(QueueFileTrace.traceId(JOB, FILE));
            assertThat(span("queue.filter").getTraceId()).isNotEqualTo(span("outer").getTraceId());
        }

        @Test
        void 작업의_반환값을_그대로_돌려준다() {
            // when
            String result = fileTrace.inFileTrace(GenerationQueues.PREPARE_FILE,
                    envelope(GenerationQueues.PREPARE_FILE, JOB, FILE, null, 1), () -> "done");

            // then
            assertThat(result).isEqualTo("done");
        }
    }

    // 합성 부모는 export 되지 않아 Langfuse 에서 단계 스팬들이 평평하게 나열됐다(DEV-704). 파일의 첫 단계(prepare-file) 메시지를 받자마자
    // 그 id 로 루트 스팬을 열고 바로 닫아 export 한다 — 파일이 중간에 죽거나 완료 처리가 안 돼도 계층이 남도록 끝이 아니라 시작에 낸다.
    @Nested
    class 루트_스팬 {

        @Test
        void prepare_file_메시지면_합성_부모_id_로_루트_스팬을_내고_단계_묶음_스팬이_그_아래_붙는다() {
            // given
            jobOf("member-1");

            // when
            fileTrace.inFileTrace(GenerationQueues.PREPARE_FILE, envelope(GenerationQueues.PREPARE_FILE, JOB, FILE, null, 1), () -> { });
            fileTrace.inFileTrace(GenerationQueues.GENERATE, envelope(GenerationQueues.GENERATE, JOB, FILE, "b-1", 1), () -> { });

            // then
            SpanData root = span(QueueFileTrace.ROOT_SPAN_NAME);
            assertThat(root.getTraceId()).isEqualTo(QueueFileTrace.traceId(JOB, FILE));
            assertThat(root.getSpanId()).isEqualTo(QueueFileTrace.parentSpanId(JOB, FILE));
            assertThat(root.getParentSpanContext().isValid()).isFalse();
            assertThat(span("stage.prepare-file").getParentSpanId()).isEqualTo(root.getSpanId());
            assertThat(span("stage.generate").getParentSpanId()).isEqualTo(root.getSpanId());
        }

        @Test
        void 루트_스팬은_작업을_시작하기_전에_이미_닫혀_export_된다() {
            // given
            jobOf("member-1");

            // when & then — 작업이 실패해도 루트는 남는다
            assertThatThrownBy(() -> fileTrace.inFileTrace(GenerationQueues.PREPARE_FILE,
                    envelope(GenerationQueues.PREPARE_FILE, JOB, FILE, null, 1), () -> {
                        assertThatCode(() -> span(QueueFileTrace.ROOT_SPAN_NAME)).doesNotThrowAnyException();
                        throw new IllegalStateException("boom");
                    })).isInstanceOf(IllegalStateException.class);
            assertThat(span(QueueFileTrace.ROOT_SPAN_NAME).getParentSpanContext().isValid()).isFalse();
        }

        @Test
        void 루트_스팬에_트레이스_이름_세션_사용자_파일을_싣는다() {
            // given
            jobOf("member-1");

            // when
            fileTrace.inFileTrace(GenerationQueues.PREPARE_FILE, envelope(GenerationQueues.PREPARE_FILE, JOB, FILE, null, 1), () -> { });

            // then
            SpanData root = span(QueueFileTrace.ROOT_SPAN_NAME);
            assertThat(attr(root, "langfuse.trace.name")).isEqualTo("quiz-generation/STAGED");
            assertThat(attr(root, "langfuse.session.id")).isEqualTo(JOB);
            assertThat(attr(root, "langfuse.user.id")).isEqualTo("member-1");
            assertThat(attr(root, "langfuse.trace.metadata.file_id")).isEqualTo(FILE);
        }

        // 기존 경로(LlmFileTrace.tagLlmInputTokens, DEV-606)처럼 트레이스를 문서 크기로 거르고 정렬할 수 있게 한다 (DEV-710)
        @Test
        void 루트_스팬에_파일에_저장된_LLM_입력_토큰_수를_싣는다() {
            // given
            jobOf("member-1");
            fileOf(48_210);

            // when
            fileTrace.inFileTrace(GenerationQueues.PREPARE_FILE, envelope(GenerationQueues.PREPARE_FILE, JOB, FILE, null, 1), () -> { });

            // then
            SpanData root = span(QueueFileTrace.ROOT_SPAN_NAME);
            assertThat(root.getAttributes().get(AttributeKey.longKey("langfuse.trace.metadata.llm_input_tokens")))
                    .isEqualTo(48_210L);
        }

        @Test
        void 저장된_토큰_수가_없으면_토큰_수_태그를_남기지_않는다() {
            // given — 측정 전이거나 내용이 바뀌어 비어 있는 파일
            jobOf("member-1");
            fileOf(null);

            // when
            fileTrace.inFileTrace(GenerationQueues.PREPARE_FILE, envelope(GenerationQueues.PREPARE_FILE, JOB, FILE, null, 1), () -> { });

            // then
            SpanData root = span(QueueFileTrace.ROOT_SPAN_NAME);
            assertThat(root.getAttributes().get(AttributeKey.longKey("langfuse.trace.metadata.llm_input_tokens"))).isNull();
        }

        @Test
        void 다른_큐_메시지는_파일을_조회하지_않는다() {
            // given — 메시지마다 파일을 읽으면 전사 창·묶음 수만큼 조회가 늘어난다
            jobOf("member-1");

            // when
            fileTrace.inFileTrace(GenerationQueues.GENERATE, envelope(GenerationQueues.GENERATE, JOB, FILE, "b-1", 1), () -> { });

            // then
            verify(contents, never()).findById(any());
        }

        @Test
        void 다른_큐_메시지는_루트_스팬을_내지_않는다() {
            // given
            jobOf("member-1");

            // when
            for (String queue : new String[] {GenerationQueues.TRANSCRIBE_WINDOW, GenerationQueues.CHUNK_INPUT,
                    GenerationQueues.CONCEPT, GenerationQueues.GENERATE, GenerationQueues.FILTER}) {
                fileTrace.inFileTrace(queue, envelope(queue, JOB, FILE, "u-1", 1), () -> { });
            }

            // then
            assertThat(exporter.getFinishedSpanItems())
                    .noneSatisfy(s -> assertThat(s.getName()).isEqualTo(QueueFileTrace.ROOT_SPAN_NAME));
        }
    }

    // 메시지 스팬이 전부 루트 바로 아래 형제면 전사 창 수십 개·개념·생성이 한 줄로 섞여 보인다(DEV-704). 루트와 메시지 스팬 사이에 단계 묶음
    // 스팬 stage.<단계> 를 둔다 — span id 를 (jobId, fileId, 단계) 에서 결정론적으로 만들어, 메시지마다 같은 id 로 열고 바로 닫아 export 한다.
    // 실제로 돈 단계만 묶음이 생기고, prepare-file 메시지와 무관하게 어느 메시지든 자기 묶음을 스스로 낸다.
    // 묶음 막대가 단계 전체 시간을 보이도록, 시작은 그 단계의 첫 메시지 시각에 고정하고 메시지가 시작·종료할 때마다 그 시점까지로 다시 낸다 —
    // 같은 id 의 마지막 export 가 남으면 막대는 첫 메시지 시작부터 마지막 메시지 종료까지가 된다.
    @Nested
    class 단계_묶음_스팬 {

        private java.util.List<SpanData> spans(String name) {
            return exporter.getFinishedSpanItems().stream().filter(s -> s.getName().equals(name)).toList();
        }

        @Test
        void 같은_단계의_메시지_스팬들은_같은_묶음_스팬_아래_놓인다() {
            // given
            jobOf("member-1");

            // when — 전사 창 둘
            fileTrace.inFileTrace(GenerationQueues.TRANSCRIBE_WINDOW, envelope(GenerationQueues.TRANSCRIBE_WINDOW, JOB, FILE, "w-1", 1), () -> { });
            fileTrace.inFileTrace(GenerationQueues.TRANSCRIBE_WINDOW, envelope(GenerationQueues.TRANSCRIBE_WINDOW, JOB, FILE, "w-2", 1), () -> { });

            // then
            String groupId = QueueFileTrace.stageSpanId(JOB, FILE, GenerationQueues.TRANSCRIBE_WINDOW);
            assertThat(spans("queue.transcribe-window")).hasSize(2)
                    .allSatisfy(s -> assertThat(s.getParentSpanId()).isEqualTo(groupId));
            assertThat(spans("stage.transcribe-window")).hasSize(4).allSatisfy(group -> {
                assertThat(group.getSpanId()).isEqualTo(groupId);
                assertThat(group.getTraceId()).isEqualTo(QueueFileTrace.traceId(JOB, FILE));
                assertThat(group.getParentSpanId()).isEqualTo(QueueFileTrace.parentSpanId(JOB, FILE));
            });
        }

        @Test
        void 묶음_스팬은_단계의_첫_메시지_시각에_시작해_메시지가_끝날_때마다_그때까지로_다시_나간다() {
            // when — 전사 창 둘이 차례로 처리된다
            for (String window : new String[] {"w-1", "w-2"}) {
                fileTrace.inFileTrace(GenerationQueues.TRANSCRIBE_WINDOW,
                        envelope(GenerationQueues.TRANSCRIBE_WINDOW, JOB, FILE, window, 1), QueueFileTraceTest::pause);
            }

            // then — 시작은 전부 같고(첫 메시지 시각), 끝은 뒤로 갈수록 늘어 마지막 export 가 마지막 메시지의 끝을 덮는다
            java.util.List<SpanData> groups = spans("stage.transcribe-window");
            java.util.List<SpanData> messages = spans("queue.transcribe-window");
            assertThat(groups).hasSize(4);
            assertThat(groups).extracting(SpanData::getStartEpochNanos).containsOnly(groups.get(0).getStartEpochNanos());
            assertThat(groups.get(0).getStartEpochNanos()).isLessThanOrEqualTo(messages.get(0).getStartEpochNanos());
            assertThat(groups).extracting(SpanData::getEndEpochNanos).isSorted();
            assertThat(groups.get(3).getEndEpochNanos()).isGreaterThanOrEqualTo(messages.get(1).getEndEpochNanos());
            assertThat(groups.get(3).getEndEpochNanos() - groups.get(3).getStartEpochNanos())
                    .isGreaterThanOrEqualTo(java.time.Duration.ofMillis(10).toNanos());
        }

        @Test
        void 작업이_실패해도_묶음_스팬은_그_메시지의_끝까지로_다시_나간다() {
            // when & then
            assertThatThrownBy(() -> fileTrace.inFileTrace(GenerationQueues.CONCEPT,
                    envelope(GenerationQueues.CONCEPT, JOB, FILE, "c-1", 1), () -> {
                        pause();
                        throw new IllegalStateException("boom");
                    })).isInstanceOf(IllegalStateException.class);
            java.util.List<SpanData> groups = spans("stage.concept");
            assertThat(groups).hasSize(2);
            assertThat(groups.get(1).getEndEpochNanos()).isGreaterThanOrEqualTo(span("queue.concept").getEndEpochNanos());
        }

        @Test
        void 같은_단계라도_파일이_다르면_묶음의_시작_시각을_따로_잡는다() {
            // given
            String otherFile = "5e6f7a8b-9c0d-4e1f-a2b3-c4d5e6f7a8b9";

            // when
            fileTrace.inFileTrace(GenerationQueues.CONCEPT, envelope(GenerationQueues.CONCEPT, JOB, FILE, "c-1", 1), QueueFileTraceTest::pause);
            fileTrace.inFileTrace(GenerationQueues.CONCEPT, envelope(GenerationQueues.CONCEPT, JOB, otherFile, "c-1", 1), () -> { });

            // then
            java.util.List<SpanData> groups = spans("stage.concept");
            assertThat(groups.get(2).getTraceId()).isEqualTo(QueueFileTrace.traceId(JOB, otherFile));
            assertThat(groups.get(2).getStartEpochNanos()).isGreaterThan(groups.get(0).getStartEpochNanos());
        }

        @Test
        void 단계가_다르면_묶음_스팬도_다르다() {
            // when
            fileTrace.inFileTrace(GenerationQueues.TRANSCRIBE_WINDOW, envelope(GenerationQueues.TRANSCRIBE_WINDOW, JOB, FILE, "w-1", 1), () -> { });
            fileTrace.inFileTrace(GenerationQueues.CONCEPT, envelope(GenerationQueues.CONCEPT, JOB, FILE, "c-1", 1), () -> { });

            // then
            assertThat(span("queue.concept").getParentSpanId()).isEqualTo(span("stage.concept").getSpanId());
            assertThat(span("queue.concept").getParentSpanId()).isNotEqualTo(span("queue.transcribe-window").getParentSpanId());
        }

        @Test
        void 전사_DLQ_메시지는_전사_묶음_아래_놓인다() {
            // when — 끝내 실패한 창의 기록도 전사 단계의 일이다
            fileTrace.inFileTrace(GenerationQueues.TRANSCRIBE_WINDOW_DLQ,
                    envelope(GenerationQueues.TRANSCRIBE_WINDOW_DLQ, JOB, FILE, "w-1", 1), () -> { });

            // then
            assertThat(span("queue.transcribe-window-dlq").getParentSpanId())
                    .isEqualTo(QueueFileTrace.stageSpanId(JOB, FILE, GenerationQueues.TRANSCRIBE_WINDOW));
            assertThat(span("stage.transcribe-window").getSpanId())
                    .isEqualTo(QueueFileTrace.stageSpanId(JOB, FILE, GenerationQueues.TRANSCRIBE_WINDOW));
        }

        @Test
        void 묶음_스팬은_작업을_시작하기_전에_이미_닫혀_export_된다() {
            // when & then — 작업이 실패해도 묶음은 남는다
            assertThatThrownBy(() -> fileTrace.inFileTrace(GenerationQueues.CONCEPT,
                    envelope(GenerationQueues.CONCEPT, JOB, FILE, "c-1", 1), () -> {
                        assertThatCode(() -> span("stage.concept")).doesNotThrowAnyException();
                        throw new IllegalStateException("boom");
                    })).isInstanceOf(IllegalStateException.class);
        }

        @Test
        void 묶음_스팬에도_트레이스_이름_세션_사용자_파일을_싣는다() {
            // given
            jobOf("member-1");

            // when
            fileTrace.inFileTrace(GenerationQueues.GENERATE, envelope(GenerationQueues.GENERATE, JOB, FILE, "b-1", 1), () -> { });

            // then
            SpanData group = span("stage.generate");
            assertThat(attr(group, "langfuse.trace.name")).isEqualTo("quiz-generation/STAGED");
            assertThat(attr(group, "langfuse.session.id")).isEqualTo(JOB);
            assertThat(attr(group, "langfuse.user.id")).isEqualTo("member-1");
            assertThat(attr(group, "langfuse.trace.metadata.file_id")).isEqualTo(FILE);
        }

        @Test
        void 묶음_span_id_는_16자_소문자_16진수이며_결정론적이고_루트와_다르다() {
            // when
            String spanId = QueueFileTrace.stageSpanId(JOB, FILE, GenerationQueues.CONCEPT);

            // then
            assertThat(spanId).hasSize(16).matches("[0-9a-f]+");
            assertThat(QueueFileTrace.stageSpanId(JOB, FILE, GenerationQueues.CONCEPT)).isEqualTo(spanId);
            assertThat(spanId).isNotEqualTo(QueueFileTrace.parentSpanId(JOB, FILE));
        }
    }

    @Nested
    class 트레이스_식별자 {

        @Test
        void trace_id_는_32자_span_id_는_16자_소문자_16진수이며_결정론적이다() {
            // when
            String traceId = QueueFileTrace.traceId(JOB, FILE);
            String spanId = QueueFileTrace.parentSpanId(JOB, FILE);

            // then
            assertThat(traceId).hasSize(32).matches("[0-9a-f]+");
            assertThat(spanId).hasSize(16).matches("[0-9a-f]+");
            assertThat(QueueFileTrace.traceId(JOB, FILE)).isEqualTo(traceId);
            assertThat(QueueFileTrace.parentSpanId(JOB, FILE)).isEqualTo(spanId);
            assertThat(traceId).isNotEqualTo("00000000000000000000000000000000");
        }

        @Test
        void 파일_ID_가_없으면_잡_ID_만으로_만든다() {
            // when & then — 방어: 메시지에 fileId 가 비어도 트레이스는 열린다
            fileTrace.inFileTrace(GenerationQueues.PREPARE_FILE, envelope(GenerationQueues.PREPARE_FILE, JOB, null, null, 1), () -> { });
            assertThat(span("queue.prepare-file").getTraceId()).isEqualTo(QueueFileTrace.traceId(JOB, null));
        }
    }

    @Nested
    class 트레이스_속성 {

        @Test
        void 단계_스팬마다_트레이스_이름_세션_사용자_파일을_싣는다() {
            // given — 어느 단계 메시지가 먼저 도착하든 트레이스에 반영되도록 매 단계 스팬에 싣는다
            jobOf("member-1");

            // when
            fileTrace.inFileTrace(GenerationQueues.GENERATE, envelope(GenerationQueues.GENERATE, JOB, FILE, "b-7", 3), () -> { });

            // then
            SpanData stage = span("queue.generate");
            assertThat(attr(stage, "langfuse.trace.name")).isEqualTo("quiz-generation/STAGED");
            assertThat(attr(stage, "langfuse.session.id")).isEqualTo(JOB);
            assertThat(attr(stage, "langfuse.user.id")).isEqualTo("member-1");
            assertThat(attr(stage, "langfuse.trace.metadata.file_id")).isEqualTo(FILE);
            assertThat(attr(stage, "langfuse.observation.metadata.queue")).isEqualTo(GenerationQueues.GENERATE);
            assertThat(attr(stage, "langfuse.observation.metadata.unit_id")).isEqualTo("b-7");
            assertThat(stage.getAttributes().get(AttributeKey.longKey("langfuse.observation.metadata.receive_count"))).isEqualTo(3L);
        }

        @Test
        void 잡을_찾지_못하면_사용자_태그만_생략한다() {
            // given
            when(jobs.findById(JOB)).thenReturn(Optional.empty());

            // when
            fileTrace.inFileTrace(GenerationQueues.CONCEPT, envelope(GenerationQueues.CONCEPT, JOB, FILE, "c-1", 1), () -> { });

            // then
            SpanData stage = span("queue.concept");
            assertThat(attr(stage, "langfuse.user.id")).isNull();
            assertThat(attr(stage, "langfuse.session.id")).isEqualTo(JOB);
        }

        @Test
        void 단위_ID_가_없으면_그_태그를_남기지_않는다() {
            // when
            fileTrace.inFileTrace(GenerationQueues.CHUNK_INPUT, envelope(GenerationQueues.CHUNK_INPUT, JOB, FILE, null, 1), () -> { });

            // then
            assertThat(attr(span("queue.chunk-input"), "langfuse.observation.metadata.unit_id")).isNull();
        }

        @Test
        void 작업이_예외를_던지면_단계_스팬을_ERROR_로_닫고_예외를_다시_던진다() {
            // when & then
            assertThatThrownBy(() -> fileTrace.inFileTrace(GenerationQueues.GENERATE,
                    envelope(GenerationQueues.GENERATE, JOB, FILE, "b-1", 1), () -> {
                        throw new IllegalStateException("boom");
                    })).isInstanceOf(IllegalStateException.class).hasMessage("boom");
            SpanData stage = span("queue.generate");
            assertThat(stage.getStatus().getStatusCode()).isEqualTo(StatusCode.ERROR);
            assertThat(stage.getEvents()).anySatisfy(e -> assertThat(e.getName()).isEqualTo("exception"));
        }
    }
}
