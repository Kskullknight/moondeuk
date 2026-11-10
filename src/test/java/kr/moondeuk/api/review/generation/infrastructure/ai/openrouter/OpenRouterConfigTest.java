package kr.moondeuk.api.review.generation.infrastructure.ai.openrouter;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManager;
import org.apache.hc.core5.pool.PoolStats;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.RestClient;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

// OpenRouter 전송은 OpenAI 와 같은 Apache HttpClient 5 커넥션 풀(DEV-647)이되 풀·지표 태그를 따로 둔다(DEV-700) —
// 회전 판정(OpenAI 풀)의 폭주가 전사·생성(OpenRouter 풀)을 굶기지 않고, 풀 지표가 벤더별로 갈린다.
class OpenRouterConfigTest {

    static HttpServer server;
    static String baseUrl;
    static final AtomicInteger requests = new AtomicInteger();
    static final AtomicInteger status = new AtomicInteger(200);
    static final AtomicReference<CountDownLatch> gate = new AtomicReference<>(new CountDownLatch(0));

    private OpenRouterConfig config;
    private PoolingHttpClientConnectionManager connectionManager;
    private CloseableHttpClient httpClient;
    private RestClient restClient;
    private SimpleMeterRegistry registry;

    @BeforeAll
    static void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
        server.setExecutor(Executors.newFixedThreadPool(16));
        server.createContext("/api/v1/responses", OpenRouterConfigTest::respond);
        server.start();
        baseUrl = "http://localhost:" + server.getAddress().getPort() + "/api/v1";
    }

    @AfterAll
    static void stopServer() {
        server.stop(0);
    }

    private static void respond(HttpExchange exchange) throws IOException {
        requests.incrementAndGet();
        exchange.getRequestBody().readAllBytes();
        CountDownLatch latch = gate.get();
        latch.countDown();
        try {
            latch.await(5, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        int code = status.get();
        if (code == 429) {
            exchange.getResponseHeaders().add("Retry-After", "1");
        }
        byte[] body = "{}".getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(code, body.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(body);
        }
    }

    private static OpenRouterProperties properties(int maxConnections) {
        return new OpenRouterProperties("test-key", baseUrl, Duration.ofSeconds(5), Duration.ofSeconds(5), 16384,
                "low", maxConnections, null, null, null);
    }

    private void build(int maxConnections) {
        OpenRouterProperties properties = properties(maxConnections);
        config = new OpenRouterConfig();
        connectionManager = config.openRouterConnectionManager(properties, 8);
        registry = new SimpleMeterRegistry();
        httpClient = config.openRouterHttpClient(connectionManager, properties, registry);
        restClient = config.openRouterRestClient(httpClient, properties);
    }

    private void post() {
        restClient.post().uri("/responses").body("{}").retrieve().toBodilessEntity();
    }

    @BeforeEach
    void reset() {
        requests.set(0);
        status.set(200);
        gate.set(new CountDownLatch(0));
    }

    @AfterEach
    void close() throws IOException {
        if (httpClient != null) {
            httpClient.close();
        }
    }

    @Nested
    class 커넥션_풀 {

        @Test
        void 풀_상한은_max_connections_를_따른다() {
            // given
            int maxConnections = 12;

            // when
            build(maxConnections);

            // then
            assertThat(connectionManager.getMaxTotal()).isEqualTo(12);
            assertThat(connectionManager.getDefaultMaxPerRoute()).isEqualTo(12);
        }

        @Test
        void 동시_8건이_끝나면_연결은_모두_풀에_반납된다() throws Exception {
            // given — 8건이 모두 도착할 때까지 응답을 붙잡아 연결 8개를 동시에 쓰게 한다
            build(16);
            gate.set(new CountDownLatch(8));
            ExecutorService callers = Executors.newFixedThreadPool(8);
            List<Future<?>> calls = new ArrayList<>();

            // when
            for (int i = 0; i < 8; i++) {
                calls.add(callers.submit(OpenRouterConfigTest.this::post));
            }
            for (Future<?> call : calls) {
                call.get(10, TimeUnit.SECONDS);
            }
            callers.shutdown();

            // then
            PoolStats stats = connectionManager.getTotalStats();
            assertThat(requests.get()).isEqualTo(8);
            assertThat(stats.getLeased()).isZero();
            assertThat(stats.getPending()).isZero();
            assertThat(stats.getAvailable()).isEqualTo(8);
        }
    }

    @Nested
    class 재시도 {

        @Test
        void HTTP_429_를_Apache_가_스스로_재요청하지_않는다() {
            // given — 재시도 권한은 GenerationRetry 하나
            build(16);
            status.set(429);

            // when & then
            assertThatThrownBy(OpenRouterConfigTest.this::post)
                    .isInstanceOf(HttpClientErrorException.TooManyRequests.class);
            assertThat(requests.get()).isEqualTo(1);
        }

        @Test
        void HTTP_503_도_스스로_재요청하지_않는다() {
            // given
            build(16);
            status.set(503);

            // when & then
            assertThatThrownBy(OpenRouterConfigTest.this::post)
                    .isInstanceOf(HttpServerErrorException.ServiceUnavailable.class);
            assertThat(requests.get()).isEqualTo(1);
        }
    }

    @Nested
    class 지표 {

        @Test
        void 풀_게이지를_httpclient_openrouter_태그로_등록한다() {
            // given — OpenAI 풀(httpclient=openai)과 같은 이름·다른 태그라 대시보드에서 벤더별로 갈린다
            build(16);

            // when
            post();

            // then
            assertThat(registry.get("httpcomponents.httpclient.pool.leased")
                    .tag("httpclient", "openrouter").gauge().value()).isZero();
            assertThat(registry.get("httpcomponents.httpclient.pool.available")
                    .tag("httpclient", "openrouter").gauge().value()).isEqualTo(1);
            assertThat(registry.get("httpcomponents.httpclient.pool.pending")
                    .tag("httpclient", "openrouter").gauge().value()).isZero();
        }
    }
}
