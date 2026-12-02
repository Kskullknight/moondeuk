package kr.moondeuk.api.review.generation.infrastructure.ai.openrouter;

import io.micrometer.core.instrument.MeterRegistry;
import lombok.extern.slf4j.Slf4j;
import org.apache.hc.client5.http.config.ConnectionConfig;
import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.HttpClientBuilder;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManager;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManagerBuilder;
import org.apache.hc.client5.http.observation.MetricConfig;
import org.apache.hc.client5.http.observation.binder.ConnPoolMeters;
import org.apache.hc.core5.util.TimeValue;
import org.apache.hc.core5.util.Timeout;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.HttpComponentsClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

import java.time.Duration;

// OpenRouter 호출은 OpenAI 와 같은 Apache HttpClient 5 커넥션 풀(HTTP/1.1, DEV-647)로 보내되 풀을 따로 둔다(DEV-700).
// 회전 판정(OpenAI Decisions)이 OpenAI 풀을 다 써도 전사·생성(OpenRouter)이 굶지 않고, 풀 지표가 벤더별로 갈린다.
@Slf4j
@Configuration
@EnableConfigurationProperties(OpenRouterProperties.class)
public class OpenRouterConfig {

    // 풀 게이지 httpcomponents.httpclient.pool.{leased, available, pending}{httpclient=openrouter}
    static final MetricConfig POOL_METRICS = MetricConfig.builder()
            .prefix("httpcomponents.httpclient")
            .addCommonTag("httpclient", "openrouter")
            .build();
    static final TimeValue IDLE_EVICTION = TimeValue.ofSeconds(30);
    static final TimeValue CONNECTION_TTL = TimeValue.ofMinutes(5);

    @Bean
    public PoolingHttpClientConnectionManager openRouterConnectionManager(
            OpenRouterProperties properties, @Value("${app.ai.llm.max-concurrency:8}") int llmMaxConcurrency) {
        if (properties.maxConnections() < llmMaxConcurrency) {
            log.warn("OpenRouter 커넥션 풀({})이 LLM 동시 호출 상한({})보다 작습니다 — 초과분은 풀에서 대기합니다. "
                    + "OPENROUTER_MAX_CONNECTIONS 를 올리세요", properties.maxConnections(), llmMaxConcurrency);
        }
        return PoolingHttpClientConnectionManagerBuilder.create()
                .setMaxConnTotal(properties.maxConnections())
                .setMaxConnPerRoute(properties.maxConnections())   // 경로는 openrouter.ai 하나
                .setDefaultConnectionConfig(ConnectionConfig.custom()
                        .setConnectTimeout(timeout(properties.connectTimeout()))
                        .setSocketTimeout(timeout(properties.readTimeout()))
                        .setTimeToLive(CONNECTION_TTL)
                        .build())
                .build();
    }

    @Bean
    public CloseableHttpClient openRouterHttpClient(PoolingHttpClientConnectionManager openRouterConnectionManager,
                                                   OpenRouterProperties properties, MeterRegistry meterRegistry) {
        HttpClientBuilder builder = HttpClients.custom()
                .setConnectionManager(openRouterConnectionManager)
                // 재시도 권한은 GenerationRetry 하나 — Apache 기본 전략은 429·503 을 Retry-After 뒤 스스로 다시 보낸다
                .disableAutomaticRetries()
                .evictIdleConnections(IDLE_EVICTION)
                .evictExpiredConnections()
                .setDefaultRequestConfig(RequestConfig.custom()
                        .setResponseTimeout(timeout(properties.readTimeout()))
                        .setConnectionRequestTimeout(timeout(properties.connectTimeout()))
                        .build());
        ConnPoolMeters.bindTo(builder, meterRegistry, POOL_METRICS);
        return builder.build();
    }

    // 인증 헤더는 호출마다 붙인다 — 키 미설정 검사를 호출 시점에 하기 위해(OpenAI 와 같다)
    @Bean
    public RestClient openRouterRestClient(CloseableHttpClient openRouterHttpClient, OpenRouterProperties properties) {
        return RestClient.builder()
                .baseUrl(properties.baseUrl())
                .requestFactory(new HttpComponentsClientHttpRequestFactory(openRouterHttpClient))
                .build();
    }

    // 임베딩 전용 — 같은 풀·클라이언트를 쓰되 응답 타임아웃만 짧게 건다. 임베딩 묶음은 몇 초면 끝나는데 LLM 용 3분을 그대로 쓰면
    // 응답이 멈춘 요청 하나가 임베딩 리미터 자리와 풀 연결을 3분 쥔다.
    @Bean
    public RestClient openRouterEmbeddingRestClient(
            CloseableHttpClient openRouterHttpClient, OpenRouterProperties properties,
            @Value("${app.ai.embedding.openrouter.read-timeout:PT30S}") Duration readTimeout) {
        HttpComponentsClientHttpRequestFactory factory = new HttpComponentsClientHttpRequestFactory(openRouterHttpClient);
        factory.setReadTimeout(readTimeout);
        return RestClient.builder()
                .baseUrl(properties.baseUrl())
                .requestFactory(factory)
                .build();
    }

    private static Timeout timeout(Duration duration) {
        return Timeout.ofMilliseconds(duration.toMillis());
    }
}
