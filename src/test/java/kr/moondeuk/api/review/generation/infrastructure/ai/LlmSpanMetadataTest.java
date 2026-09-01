package kr.moondeuk.api.review.generation.infrastructure.ai;

import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.Tracer;
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class LlmSpanMetadataTest {

    private InMemorySpanExporter exporter;
    private Tracer tracer;

    @BeforeEach
    void setUp() {
        exporter = InMemorySpanExporter.create();
        tracer = SdkTracerProvider.builder()
                .addSpanProcessor(SimpleSpanProcessor.create(exporter))
                .build()
                .get("test");
    }

    private SpanData tagged(java.util.function.Consumer<Span> tagging) {
        Span span = tracer.spanBuilder("chat test").startSpan();
        tagging.accept(span);
        span.end();
        return exporter.getFinishedSpanItems().get(0);
    }

    @Test
    void 논리_키에_provider_접두사를_붙여_기록한다() {
        // given
        LlmSpanMetadata metadata = new LlmSpanMetadata("langfuse.observation.metadata.", Map.of());

        // when
        SpanData span = tagged(s -> {
            metadata.tag(s, "document_name", "doc.pdf");
            metadata.tag(s, "image_count", 3L);
        });

        // then
        assertThat(span.getAttributes().get(AttributeKey.stringKey("langfuse.observation.metadata.document_name")))
                .isEqualTo("doc.pdf");
        assertThat(span.getAttributes().get(AttributeKey.longKey("langfuse.observation.metadata.image_count")))
                .isEqualTo(3L);
    }

    @Test
    void 배열_속성도_접두사를_붙여_기록한다() {
        // given
        LlmSpanMetadata metadata = new LlmSpanMetadata("langsmith.metadata.", Map.of());

        // when
        SpanData span = tagged(s -> {
            metadata.tagDoubles(s, "image_sizes_mb", List.of(1.5, 2.0));
            metadata.tagBooleans(s, "image_downscaled", List.of(true, false));
        });

        // then
        assertThat(span.getAttributes().get(AttributeKey.doubleArrayKey("langsmith.metadata.image_sizes_mb")))
                .containsExactly(1.5, 2.0);
        assertThat(span.getAttributes().get(AttributeKey.booleanArrayKey("langsmith.metadata.image_downscaled")))
                .containsExactly(true, false);
    }

    @Test
    void 기본_태그를_스팬마다_한_번에_기록한다() {
        // given — LangSmith 비용 매칭용 ls_provider가 대표 사례
        LlmSpanMetadata metadata =
                new LlmSpanMetadata("langsmith.metadata.", Map.of("ls_provider", "amazon_bedrock"));

        // when
        SpanData span = tagged(metadata::tagDefaults);

        // then
        assertThat(span.getAttributes().get(AttributeKey.stringKey("langsmith.metadata.ls_provider")))
                .isEqualTo("amazon_bedrock");
    }

    @Test
    void 기본_태그가_없으면_아무것도_기록하지_않는다() {
        // given
        LlmSpanMetadata metadata = new LlmSpanMetadata("langfuse.observation.metadata.", Map.of());

        // when
        SpanData span = tagged(metadata::tagDefaults);

        // then
        assertThat(span.getAttributes().isEmpty()).isTrue();
    }
}
