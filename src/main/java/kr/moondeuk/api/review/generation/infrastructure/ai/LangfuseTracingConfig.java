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
import java.util.Base64;

/**
 * Langfuse 전용 경량 OTel 트레이싱 구성 (DEV-457).
 *
 * LangSmithTracingConfig와 동형의 별도 파이프라인으로,
 * app.observability.provider=langfuse 일 때만 활성화되어 llmTracer 빈을 대체한다.
 * LangSmith와 달리 프로젝트는 API 키 쌍에 귀속되므로 프로젝트 헤더가 없고,
 * 인증은 Authorization: Basic base64(publicKey:secretKey) 하나로 이루어진다.
 */
@Configuration
@ConditionalOnProperty(name = "app.observability.provider", havingValue = "langfuse")
public class LangfuseTracingConfig implements DisposableBean {

    private final boolean enabled;
    private final String endpoint;
    private final String publicKey;
    private final String secretKey;
    private final Duration exportScheduleDelay;

    private SdkTracerProvider tracerProvider;

    public LangfuseTracingConfig(
            @Value("${app.observability.langfuse.enabled}") boolean enabled,
            @Value("${app.observability.langfuse.endpoint}") String endpoint,
            @Value("${app.observability.langfuse.public-key}") String publicKey,
            @Value("${app.observability.langfuse.secret-key}") String secretKey,
            @Value("${app.observability.langfuse.export-schedule-delay}") Duration exportScheduleDelay) {
        this.enabled = enabled;
        this.endpoint = endpoint;
        this.publicKey = publicKey;
        this.secretKey = secretKey;
        this.exportScheduleDelay = exportScheduleDelay;
    }

    // OTLP exporter와 LangfuseCostSource가 공용하는 인증 헤더 조립
    public static String basicAuthHeader(String publicKey, String secretKey) {
        String credentials = publicKey + ":" + secretKey;
        return "Basic " + Base64.getEncoder().encodeToString(credentials.getBytes());
    }

    @Bean
    public Tracer llmTracer() {
        if (!enabled) {
            return OpenTelemetry.noop().getTracer("moondeuk-llm");
        }
        OtlpHttpSpanExporter exporter = OtlpHttpSpanExporter.builder()
                .setEndpoint(endpoint)
                .addHeader("Authorization", basicAuthHeader(publicKey, secretKey))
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

    // Langfuse는 gen_ai.request.model + usage로 비용을 계산하므로 provider 매칭 태그가 필요 없다.
    @Bean
    public LlmSpanMetadata llmSpanMetadata() {
        return new LlmSpanMetadata("langfuse.observation.metadata.", java.util.Map.of());
    }

    // graceful shutdown 시 배치 버퍼에 남은 스팬을 flush 한다.
    @Override
    public void destroy() {
        if (tracerProvider != null) {
            tracerProvider.shutdown();
        }
    }
}
