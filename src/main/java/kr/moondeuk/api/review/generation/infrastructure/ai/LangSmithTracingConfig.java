package kr.moondeuk.api.review.generation.infrastructure.ai;

import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.api.trace.Tracer;
import io.opentelemetry.exporter.otlp.http.trace.OtlpHttpSpanExporter;
import io.opentelemetry.sdk.resources.Resource;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.export.BatchSpanProcessor;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Duration;

/**
 * LangSmith 전용 경량 OTel 트레이싱 구성 (DEV-260).
 *
 * 앱 전역 트레이싱(micrometer-tracing + Brave, traceId 로깅)과는 별개의 파이프라인이다 —
 * Micrometer 브리지는 하나만 둘 수 있어 Brave와 공존하려면 OTel SDK를 직접 구성해야 하고,
 * 전용 TracerProvider에는 LLM 스팬만 흐르므로 HTTP 스팬이 LangSmith 프로젝트를 오염시키지 않는다.
 */
@Configuration
@ConditionalOnProperty(name = "app.observability.provider", havingValue = "langsmith")
public class LangSmithTracingConfig implements DisposableBean {

    private final boolean enabled;
    private final String endpoint;
    private final String apiKey;
    private final String project;
    private final Duration exportScheduleDelay;

    private SdkTracerProvider tracerProvider;

    public LangSmithTracingConfig(
            @Value("${app.observability.langsmith.enabled}") boolean enabled,
            @Value("${app.observability.langsmith.endpoint}") String endpoint,
            @Value("${app.observability.langsmith.api-key}") String apiKey,
            @Value("${app.observability.langsmith.project}") String project,
            @Value("${app.observability.langsmith.export-schedule-delay}") Duration exportScheduleDelay) {
        this.enabled = enabled;
        this.endpoint = endpoint;
        this.apiKey = apiKey;
        this.project = project;
        this.exportScheduleDelay = exportScheduleDelay;
    }

    @Bean
    public Tracer llmTracer() {
        if (!enabled) {
            return OpenTelemetry.noop().getTracer("moondeuk-llm");
        }
        OtlpHttpSpanExporter exporter = OtlpHttpSpanExporter.builder()
                .setEndpoint(endpoint)
                .addHeader("x-api-key", apiKey)
                .addHeader("Langsmith-Project", project)
                .build();
        tracerProvider = SdkTracerProvider.builder()
                .setIdGenerator(PinnedSpanIds.idGenerator()) // 큐 파일 트레이스 루트 스팬을 결정론 id 로 export (DEV-704)
                .setResource(Resource.getDefault().toBuilder()
                        .put("service.name", "moondeuk-api")
                        .build())
                .addSpanProcessor(BatchSpanProcessor.builder(exporter)
                        .setScheduleDelay(exportScheduleDelay)
                        .build())
                .build();
        return tracerProvider.get("moondeuk-llm");
    }

    // LangSmith 가격표의 Bedrock 항목은 provider가 amazon_bedrock으로 등록되어 있어
    // semconv 값(aws.bedrock) 그대로는 비용 계산에서 제외된다 — 매칭용 provider를 기본 태그로 명시한다.
    @Bean
    public LlmSpanMetadata llmSpanMetadata() {
        return new LlmSpanMetadata("langsmith.metadata.", java.util.Map.of("ls_provider", "amazon_bedrock"));
    }

    // graceful shutdown 시 배치 버퍼에 남은 스팬을 flush 한다.
    @Override
    public void destroy() {
        if (tracerProvider != null) {
            tracerProvider.shutdown();
        }
    }
}
