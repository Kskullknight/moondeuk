package kr.moondeuk.api.review.generation.infrastructure.ai;

import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.Tracer;
import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

class LangSmithTracingConfigTest {

    private static LangSmithTracingConfig config(boolean enabled) {
        return new LangSmithTracingConfig(
                enabled,
                "http://localhost:4318/v1/traces",
                "test-api-key",
                "test-project",
                Duration.ofSeconds(5));
    }

    @Test
    void 비활성이면_기록하지_않는_noop_Tracer를_반환한다() {
        // given
        LangSmithTracingConfig config = config(false);

        // when
        Tracer tracer = config.llmTracer();
        Span span = tracer.spanBuilder("chat test").startSpan();

        // then
        assertThat(span.isRecording()).isFalse();
    }

    @Test
    void 활성이면_기록하는_Tracer를_반환한다() {
        // given
        LangSmithTracingConfig config = config(true);

        // when
        Tracer tracer = config.llmTracer();
        Span span = tracer.spanBuilder("chat test").startSpan();

        // then
        assertThat(span.isRecording()).isTrue();
        span.end();
    }
}
