package kr.moondeuk.api.review.generation.infrastructure.ai;

import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.api.trace.Tracer;
import io.opentelemetry.context.Scope;
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class LlmFileTraceTest {

    private final InMemorySpanExporter exporter = InMemorySpanExporter.create();
    private final Tracer tracer = SdkTracerProvider.builder()
            .addSpanProcessor(SimpleSpanProcessor.create(exporter))
            .build()
            .get("test");
    private final LlmFileTrace fileTrace = new LlmFileTrace(tracer);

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

    @Nested
    class 트레이스_묶기 {

        @Test
        void 파일_트레이스_안의_LLM_스팬은_파일_스팬의_자식이_된다() {
            // when
            fileTrace.inFileTrace("job-1", "member-1", "file-1", () -> {
                llmCall("chat summary");
                llmCall("chat generate");
                return null;
            });

            // then
            SpanData file = span(LlmFileTrace.SPAN_NAME);
            assertThat(List.of(span("chat summary"), span("chat generate")))
                    .allSatisfy(child -> {
                        assertThat(child.getTraceId()).isEqualTo(file.getTraceId());
                        assertThat(child.getParentSpanId()).isEqualTo(file.getSpanId());
                    });
        }

        @Test
        void 바깥에_현재_스팬이_있어도_파일_스팬은_새_트레이스의_루트가_된다() {
            // given
            Span outer = tracer.spanBuilder("outer").startSpan();

            // when
            try (Scope ignored = outer.makeCurrent()) {
                fileTrace.inFileTrace("job-1", "member-1", "file-1", () -> null);
            }
            outer.end();

            // then
            SpanData file = span(LlmFileTrace.SPAN_NAME);
            assertThat(file.getParentSpanContext().isValid()).isFalse();
            assertThat(file.getTraceId()).isNotEqualTo(span("outer").getTraceId());
        }

        @Test
        void 작업의_반환값을_그대로_돌려준다() {
            // when
            String result = fileTrace.inFileTrace("job-1", "member-1", "file-1", () -> "done");

            // then
            assertThat(result).isEqualTo("done");
        }
    }

    @Nested
    class 트레이스_속성 {

        @Test
        void 잡은_세션_회원은_사용자_파일은_트레이스_메타데이터로_남긴다() {
            // when
            fileTrace.inFileTrace("job-1", "member-1", "file-1", () -> null);

            // then
            SpanData file = span(LlmFileTrace.SPAN_NAME);
            assertThat(attr(file, "langfuse.session.id")).isEqualTo("job-1");
            assertThat(attr(file, "langfuse.user.id")).isEqualTo("member-1");
            assertThat(attr(file, "langfuse.trace.metadata.file_id")).isEqualTo("file-1");
            assertThat(attr(file, "langfuse.trace.name")).isEqualTo("quiz-generation");
        }

        @Test
        void 경로가_정해지면_트레이스_이름과_경로_파일_형식을_남긴다() {
            // when
            fileTrace.inFileTrace("job-1", "member-1", "file-1", () -> {
                fileTrace.tagRoute("CLUSTER", "MD");
                llmCall("chat generate");
                return null;
            });

            // then
            SpanData file = span(LlmFileTrace.SPAN_NAME);
            assertThat(attr(file, "langfuse.trace.name")).isEqualTo("quiz-generation/CLUSTER");
            assertThat(attr(file, "langfuse.trace.metadata.route")).isEqualTo("CLUSTER");
            assertThat(attr(file, "langfuse.trace.metadata.file_type")).isEqualTo("MD");
        }

        @Test
        void LLM_입력_토큰_수를_트레이스_메타데이터로_남긴다() {
            // when
            fileTrace.inFileTrace("job-1", "member-1", "file-1", () -> {
                fileTrace.tagLlmInputTokens(13_000);
                return null;
            });

            // then
            SpanData file = span(LlmFileTrace.SPAN_NAME);
            assertThat(file.getAttributes().get(AttributeKey.longKey("langfuse.trace.metadata.llm_input_tokens")))
                    .isEqualTo(13_000L);
        }

        @Test
        void LLM_입력_토큰_수가_없으면_태그를_남기지_않는다() {
            // when
            fileTrace.inFileTrace("job-1", "member-1", "file-1", () -> {
                fileTrace.tagLlmInputTokens(null);
                return null;
            });

            // then
            SpanData file = span(LlmFileTrace.SPAN_NAME);
            assertThat(file.getAttributes().get(AttributeKey.longKey("langfuse.trace.metadata.llm_input_tokens")))
                    .isNull();
        }

        @Test
        void 실패를_기록하면_파일_스팬이_ERROR가_되고_실패_코드를_남긴다() {
            // when
            fileTrace.inFileTrace("job-1", "member-1", "file-1", () -> {
                fileTrace.tagFailure("EMPTY_CONTENT");
                return null;
            });

            // then
            SpanData file = span(LlmFileTrace.SPAN_NAME);
            assertThat(file.getStatus().getStatusCode()).isEqualTo(StatusCode.ERROR);
            assertThat(attr(file, "langfuse.trace.metadata.failure_code")).isEqualTo("EMPTY_CONTENT");
        }

        @Test
        void 작업이_예외를_던지면_파일_스팬을_ERROR로_닫고_예외를_다시_던진다() {
            // when & then
            assertThatThrownBy(() -> fileTrace.inFileTrace("job-1", "member-1", "file-1", () -> {
                throw new IllegalStateException("boom");
            })).isInstanceOf(IllegalStateException.class);
            SpanData file = span(LlmFileTrace.SPAN_NAME);
            assertThat(file.getStatus().getStatusCode()).isEqualTo(StatusCode.ERROR);
            assertThat(file.getEvents()).anySatisfy(e -> assertThat(e.getName()).isEqualTo("exception"));
        }
    }
}
