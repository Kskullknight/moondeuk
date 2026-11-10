package kr.moondeuk.api.review.generation.infrastructure.ai;

import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanContext;
import io.opentelemetry.api.trace.TraceFlags;
import io.opentelemetry.api.trace.TraceState;
import io.opentelemetry.api.trace.Tracer;
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

// OTel SpanBuilder 에는 span id 를 지정하는 API 가 없다 — 큐 파일 트레이스의 루트 스팬을 결정론 id 로 export 하려고(DEV-704)
// 트레이서 프로바이더에 ID 생성기를 끼워, 지정한 스팬 하나만 정해 둔 trace id·span id 로 열고 나머지는 무작위로 둔다.
class PinnedSpanIdsTest {

    private static final String TRACE_ID = "0af7651916cd43dd8448eb211c80319c";
    private static final String SPAN_ID = "b7ad6b7169203331";

    private final InMemorySpanExporter exporter = InMemorySpanExporter.create();
    private final Tracer tracer = SdkTracerProvider.builder()
            .setIdGenerator(PinnedSpanIds.idGenerator())
            .addSpanProcessor(SimpleSpanProcessor.create(exporter))
            .build()
            .get("test");

    private SpanData span(String name) {
        return exporter.getFinishedSpanItems().stream()
                .filter(s -> s.getName().equals(name))
                .findFirst()
                .orElseThrow();
    }

    @Nested
    class 지정한_스팬 {

        @Test
        void 정해_둔_trace_id_와_span_id_로_부모_없는_루트가_된다() {
            // when
            Span root = PinnedSpanIds.startRoot(tracer.spanBuilder("root"), TRACE_ID, SPAN_ID);
            root.end();

            // then
            SpanData exported = span("root");
            assertThat(exported.getTraceId()).isEqualTo(TRACE_ID);
            assertThat(exported.getSpanId()).isEqualTo(SPAN_ID);
            assertThat(exported.getParentSpanContext().isValid()).isFalse();
        }

        @Test
        void 바깥에_현재_스팬이_있어도_루트가_된다() {
            // given
            Span outer = tracer.spanBuilder("outer").startSpan();

            // when
            try (var ignored = outer.makeCurrent()) {
                PinnedSpanIds.startRoot(tracer.spanBuilder("root"), TRACE_ID, SPAN_ID).end();
            }
            outer.end();

            // then
            assertThat(span("root").getTraceId()).isEqualTo(TRACE_ID);
            assertThat(span("root").getParentSpanContext().isValid()).isFalse();
        }
    }

    // 단계 묶음 스팬(DEV-704)처럼 부모 아래에 놓이면서 span id 만 정해 둬야 하는 스팬 — trace id 는 부모 것을 물려받는다
    @Nested
    class 지정한_자식_스팬 {

        private final SpanContext parent = SpanContext.createFromRemoteParent(TRACE_ID, "00f067aa0ba902b7",
                TraceFlags.getSampled(), TraceState.getDefault());

        @Test
        void 정해_둔_span_id_로_부모의_트레이스에_부모_아래_놓인다() {
            // when
            PinnedSpanIds.startChild(tracer.spanBuilder("child"), parent, SPAN_ID).end();

            // then
            SpanData exported = span("child");
            assertThat(exported.getSpanId()).isEqualTo(SPAN_ID);
            assertThat(exported.getTraceId()).isEqualTo(TRACE_ID);
            assertThat(exported.getParentSpanId()).isEqualTo(parent.getSpanId());
        }

        @Test
        void 바깥에_현재_스팬이_있어도_지정한_부모_아래_놓인다() {
            // given
            Span outer = tracer.spanBuilder("outer").startSpan();

            // when
            try (var ignored = outer.makeCurrent()) {
                PinnedSpanIds.startChild(tracer.spanBuilder("child"), parent, SPAN_ID).end();
            }
            outer.end();

            // then
            assertThat(span("child").getTraceId()).isEqualTo(TRACE_ID);
            assertThat(span("child").getParentSpanId()).isEqualTo(parent.getSpanId());
        }

        @Test
        void 지정한_뒤에_여는_스팬은_무작위_id_를_받는다() {
            // given
            PinnedSpanIds.startChild(tracer.spanBuilder("child"), parent, SPAN_ID).end();

            // when
            tracer.spanBuilder("other").startSpan().end();

            // then
            assertThat(span("other").getSpanId()).isNotEqualTo(SPAN_ID);
        }
    }

    @Nested
    class 그_밖의_스팬 {

        @Test
        void 지정한_뒤에_여는_스팬은_무작위_id_를_받는다() {
            // given
            PinnedSpanIds.startRoot(tracer.spanBuilder("root"), TRACE_ID, SPAN_ID).end();

            // when
            tracer.spanBuilder("other").startSpan().end();

            // then
            SpanData other = span("other");
            assertThat(other.getTraceId()).isNotEqualTo(TRACE_ID);
            assertThat(other.getSpanId()).isNotEqualTo(SPAN_ID);
            assertThat(other.getSpanContext().isValid()).isTrue();
        }
    }
}
