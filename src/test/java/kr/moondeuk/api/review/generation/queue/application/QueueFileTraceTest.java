package kr.moondeuk.api.review.generation.queue.application;

import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.api.trace.Tracer;
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;
import kr.moondeuk.api.review.generation.domain.QuizGenerationJob;
import kr.moondeuk.api.review.generation.repository.QuizGenerationJobRepository;
import kr.moondeuk.api.shared.infrastructure.queue.TaskEnvelope;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

// 큐 파이프라인(DEV-694)에서 파일 하나의 메시지들이 서로 다른 워커·스레드·태스크에서 처리돼도 Langfuse 트레이스 하나로 모이게 한다(DEV-703).
// trace id 를 (jobId, fileId) 에서 결정론적으로 만들고, 메시지마다 단계 스팬을 그 합성 부모 아래에 연다 — LlmFileTrace(DEV-583)의 큐 버전.
class QueueFileTraceTest {

    private static final String JOB = "8f2c6b1e-4d3a-4e2f-9a7b-0c1d2e3f4a5b";
    private static final String FILE = "a04480ec-a710-4c7d-84d5-da94c8a2cdc0";

    private final InMemorySpanExporter exporter = InMemorySpanExporter.create();
    private final Tracer tracer = SdkTracerProvider.builder()
            .addSpanProcessor(SimpleSpanProcessor.create(exporter))
            .build()
            .get("test");
    private final QuizGenerationJobRepository jobs = mock(QuizGenerationJobRepository.class);
    private final QueueFileTrace fileTrace = new QueueFileTrace(tracer, jobs);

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

    private void jobOf(String memberId) {
        QuizGenerationJob job = mock(QuizGenerationJob.class);
        when(job.getMemberId()).thenReturn(memberId);
        when(jobs.findById(JOB)).thenReturn(Optional.of(job));
    }

    @Nested
    class 트레이스_묶기 {

        @Test
        void 같은_잡_같은_파일의_메시지들은_큐가_달라도_같은_트레이스에_같은_부모_아래_놓인다() {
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
            assertThat(generate.getParentSpanId()).isEqualTo(transcribe.getParentSpanId());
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
