package kr.moondeuk.api.review.generation.infrastructure.ai.openai;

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

// OpenAI 전송은 Apache HttpClient 5 커넥션 풀이다(DEV-647) — JDK HttpClient 의 HTTP/2 는 동시 요청 뒤 고아 연결이 첫 요청 본문을
// 쥔 채 남았다(JDK-8326498). 풀 반납·자동 재시도 끔·풀 지표를 로컬 스텁 서버로 확인한다.
class OpenAiConfigTest {

    static HttpServer server;
    static String baseUrl;
    static final AtomicInteger requests = new AtomicInteger();
    static final AtomicInteger status = new AtomicInteger(200);
    // 도착한 요청을 붙잡아 두는 관문 — 동시 요청이 연결을 하나씩 따로 쥐게 해 풀 크기를 결정적으로 만든다
    static final AtomicReference<CountDownLatch> gate = new AtomicReference<>(new CountDownLatch(0));

    private OpenAiConfig config;
    private PoolingHttpClientConnectionManager connectionManager;
    private CloseableHttpClient httpClient;
    private RestClient restClient;
    private SimpleMeterRegistry registry;

    @BeforeAll
    static void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
        server.setExecutor(Executors.newFixedThreadPool(16));
        server.createContext("/v1/responses", OpenAiConfigTest::respond);
        server.start();
        baseUrl = "http://localhost:" + server.getAddress().getPort() + "/v1";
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

    private static OpenAiProperties properties(int maxConnections) {
        return new OpenAiProperties("test-key", baseUrl, Duration.ofSeconds(5), Duration.ofSeconds(5), 16384,
                "low", maxConnections);
    }

    private void build(int maxConnections) {
        OpenAiProperties properties = properties(maxConnections);
        config = new OpenAiConfig();
        connectionManager = config.openAiConnectionManager(properties, 8);
        registry = new SimpleMeterRegistry();
        httpClient = config.openAiHttpClient(connectionManager, properties, registry);
        restClient = config.openAiRestClient(httpClient, properties);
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
            assertThat(connectionManager.getTotalStats().getMax()).isEqualTo(12);
        }

        @Test
        void 동시_8건이_끝나면_연결은_모두_풀에_반납되고_고아가_없다() throws Exception {
            // given — 8건이 모두 도착할 때까지 응답을 붙잡아 연결 8개를 동시에 쓰게 한다
            build(16);
            gate.set(new CountDownLatch(8));
            ExecutorService callers = Executors.newFixedThreadPool(8);
            List<Future<?>> calls = new ArrayList<>();

            // when
            for (int i = 0; i < 8; i++) {
                calls.add(callers.submit(OpenAiConfigTest.this::post));
            }
            for (Future<?> call : calls) {
                call.get(10, TimeUnit.SECONDS);
            }
            callers.shutdown();

            // then — 빌린 연결 0, 대기 0, 쉬는 연결 8: 연결 수가 요청 수를 넘지 않고 전부 재사용 가능한 상태
            PoolStats stats = connectionManager.getTotalStats();
            assertThat(requests.get()).isEqualTo(8);
            assertThat(stats.getLeased()).isZero();
            assertThat(stats.getPending()).isZero();
            assertThat(stats.getAvailable()).isEqualTo(8);
        }

        @Test
        void 반납된_연결을_다음_요청이_재사용한다() throws Exception {
            // given
            build(16);
            post();

            // when
            post();
            post();

            // then — 순차 요청은 연결 하나로 충분하다
            assertThat(connectionManager.getTotalStats().getAvailable()).isEqualTo(1);
        }
    }

    @Nested
    class 재시도 {

        @Test
        void HTTP_429_를_Apache_가_스스로_재요청하지_않는다() {
            // given — Apache 기본 전략은 429 를 Retry-After 뒤 1회 다시 보낸다. 재시도 권한은 GenerationRetry 하나여야 한다
            build(16);
            status.set(429);

            // when & then
            assertThatThrownBy(OpenAiConfigTest.this::post)
                    .isInstanceOf(HttpClientErrorException.TooManyRequests.class);
            assertThat(requests.get()).isEqualTo(1);
        }

        @Test
        void HTTP_503_도_스스로_재요청하지_않는다() {
            // given
            build(16);
            status.set(503);

            // when & then
            assertThatThrownBy(OpenAiConfigTest.this::post)
                    .isInstanceOf(org.springframework.web.client.HttpServerErrorException.ServiceUnavailable.class);
            assertThat(requests.get()).isEqualTo(1);
        }
    }

    @Nested
    class 지표 {

        @Test
        void 풀_게이지를_httpclient_openai_태그로_등록한다() {
            // given — 접두사는 Spring 의 http.client.requests 와 섞이지 않게 httpcomponents.httpclient
            build(16);

            // when
            post();

            // then
            assertThat(registry.get("httpcomponents.httpclient.pool.leased")
                    .tag("httpclient", "openai").gauge().value()).isZero();
            assertThat(registry.get("httpcomponents.httpclient.pool.available")
                    .tag("httpclient", "openai").gauge().value()).isEqualTo(1);
            assertThat(registry.get("httpcomponents.httpclient.pool.pending")
                    .tag("httpclient", "openai").gauge().value()).isZero();
        }
    }

    @Nested
    class 종료 {

        @Test
        void 클라이언트를_닫으면_쉬던_연결도_닫힌다() throws IOException {
            // given
            build(16);
            post();

            // when
            httpClient.close();

            // then
            assertThat(connectionManager.getTotalStats().getAvailable()).isZero();
        }
    }
}
