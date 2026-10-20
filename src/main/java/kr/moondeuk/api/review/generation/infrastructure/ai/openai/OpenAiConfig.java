package kr.moondeuk.api.review.generation.infrastructure.ai.openai;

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

// OpenAI 호출은 Apache HttpClient 5 커넥션 풀(HTTP/1.1)로 보낸다(DEV-647). JDK HttpClient 의 HTTP/2 는 동시 요청 뒤 여분 연결이
// GOAWAY 만 보내고 닫히지 않아 첫 요청 본문(전사 요청, 최대 ~10MB)을 쥔 채 쌓였다 — 운영 힙 덤프로 확인, JDK-8326498(21u 백포트 없음).
@Slf4j
@Configuration
@EnableConfigurationProperties(OpenAiProperties.class)
public class OpenAiConfig {

    // 풀 게이지 httpcomponents.httpclient.pool.{leased, available, pending}{httpclient=openai} — 기본 접두사(http.client)는
    // Spring 의 http.client.requests 와 섞여 바꾼다. pending > 0 이면 풀이 LLM 동시 호출 상한보다 작다는 신호
    static final MetricConfig POOL_METRICS = MetricConfig.builder()
            .prefix("httpcomponents.httpclient")
            .addCommonTag("httpclient", "openai")
            .build();
    // 서버(Cloudflare) 쪽 유휴 종료보다 먼저 우리가 닫아, 이미 끊긴 연결에 요청을 실어 보내지 않게 한다
    static final TimeValue IDLE_EVICTION = TimeValue.ofSeconds(30);
    // 연결 수명 상한 — 로드밸런서 교체·DNS 변경에도 한 연결이 영원히 살지 않게
    static final TimeValue CONNECTION_TTL = TimeValue.ofMinutes(5);

    // 종료 시 Spring 이 close() 를 부른다(AutoCloseable 추론)
    @Bean
    public PoolingHttpClientConnectionManager openAiConnectionManager(
            OpenAiProperties properties, @Value("${app.ai.llm.max-concurrency:8}") int llmMaxConcurrency) {
        if (properties.maxConnections() < llmMaxConcurrency) {
            // 기동은 막지 않는다 — 리미터 값만 올린 배포가 실패하는 대신 풀 대기(pending 지표)로 드러난다
            log.warn("OpenAI 커넥션 풀({})이 LLM 동시 호출 상한({})보다 작습니다 — 초과분은 풀에서 대기합니다. "
                    + "OPENAI_MAX_CONNECTIONS 를 올리세요", properties.maxConnections(), llmMaxConcurrency);
        }
        return PoolingHttpClientConnectionManagerBuilder.create()
                .setMaxConnTotal(properties.maxConnections())
                .setMaxConnPerRoute(properties.maxConnections())   // 경로는 api.openai.com 하나
                .setDefaultConnectionConfig(ConnectionConfig.custom()
                        // 연결 타임아웃 — 없으면 연결 대기가 무한이라 LlmConcurrencyLimiter 퍼밋을 쥔 채 멈춘다(DEV-590)
                        .setConnectTimeout(timeout(properties.connectTimeout()))
                        // 본문 읽기 중 멈춤 — 헤더를 받은 뒤 본문이 멈춰도 readTimeout 에 끊는다
                        .setSocketTimeout(timeout(properties.readTimeout()))
                        .setTimeToLive(CONNECTION_TTL)
                        .build())
                .build();
    }

    @Bean
    public CloseableHttpClient openAiHttpClient(PoolingHttpClientConnectionManager openAiConnectionManager,
                                               OpenAiProperties properties, MeterRegistry meterRegistry) {
        HttpClientBuilder builder = HttpClients.custom()
                .setConnectionManager(openAiConnectionManager)
                // 재시도 권한은 GenerationRetry 하나 — Apache 기본 전략은 429·503 을 Retry-After 뒤 1회 스스로 다시 보내
                // 재시도 횟수·Retry-After 처리(DEV-610)를 가린다
                .disableAutomaticRetries()
                .evictIdleConnections(IDLE_EVICTION)
                .evictExpiredConnections()
                .setDefaultRequestConfig(RequestConfig.custom()
                        // 응답 헤더 대기 상한
                        .setResponseTimeout(timeout(properties.readTimeout()))
                        // 풀이 꽉 찼을 때 연결을 빌리는 대기 — 풀 ≥ 리미터면 일어나지 않으므로 빨리 실패
                        .setConnectionRequestTimeout(timeout(properties.connectTimeout()))
                        .build());
        ConnPoolMeters.bindTo(builder, meterRegistry, POOL_METRICS);
        return builder.build();
    }

    // notionRestClient 등 다른 RestClient 빈이 있어 이름으로 주입한다(@Qualifier("openAiRestClient")).
    // 인증 헤더는 호출마다 붙인다 — 키 미설정 검사를 호출 시점에 하기 위해.
    // 타임아웃은 전부 HttpClient 쪽에 둔다. 요청 팩토리는 빈이 아니라 destroy() 로 클라이언트를 두 번 닫지 않는다.
    @Bean
    public RestClient openAiRestClient(CloseableHttpClient openAiHttpClient, OpenAiProperties properties) {
        return RestClient.builder()
                .baseUrl(properties.baseUrl())
                .requestFactory(new HttpComponentsClientHttpRequestFactory(openAiHttpClient))
                .build();
    }

    private static Timeout timeout(Duration duration) {
        return Timeout.ofMilliseconds(duration.toMillis());
    }
}
