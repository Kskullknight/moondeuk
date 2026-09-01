package kr.moondeuk.api.review.generation.infrastructure.ai;

import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.Tracer;
import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

class LangfuseTracingConfigTest {

    private static LangfuseTracingConfig config(boolean enabled) {
        return new LangfuseTracingConfig(
                enabled,
                "http://localhost:4318/api/public/otel/v1/traces",
                "pk-lf-test",
                "sk-lf-test",
                Duration.ofSeconds(5));
    }

    @Test
    void 비활성이면_기록하지_않는_noop_Tracer를_반환한다() {
        // given
        LangfuseTracingConfig config = config(false);

        // when
        Tracer tracer = config.llmTracer();
        Span span = tracer.spanBuilder("chat test").startSpan();

        // then
        assertThat(span.isRecording()).isFalse();
    }

    @Test
    void 활성이면_기록하는_Tracer를_반환한다() {
        // given
        LangfuseTracingConfig config = config(true);

        // when
        Tracer tracer = config.llmTracer();
        Span span = tracer.spanBuilder("chat test").startSpan();

        // then
        assertThat(span.isRecording()).isTrue();
        span.end();
    }

    @Test
    void 공개키와_비밀키를_Basic_인증_헤더로_조립한다() {
        // when
        String header = LangfuseTracingConfig.basicAuthHeader("pk-lf-test", "sk-lf-test");

        // then — base64("pk-lf-test:sk-lf-test")
        assertThat(header).isEqualTo("Basic cGstbGYtdGVzdDpzay1sZi10ZXN0");
    }
}
