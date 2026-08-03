package kr.moondeuk.api.review.generation.infrastructure.ai;

import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.Tracer;
import kr.moondeuk.api.support.AbstractApiIntegrationTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import static org.assertj.core.api.Assertions.assertThat;

class LangSmithTracingIntegrationTest extends AbstractApiIntegrationTest {

    @Autowired
    private Tracer llmTracer;

    @Test
    void 테스트_컨텍스트의_llmTracer는_기록하지_않는_noop이라_외부로_export되지_않는다() {
        // when
        Span span = llmTracer.spanBuilder("guard").startSpan();

        // then
        assertThat(span.isRecording()).isFalse();
    }
}
