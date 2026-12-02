package kr.moondeuk.api.review.generation.infrastructure.ai.openrouter;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.IntStream;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpServer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import kr.moondeuk.api.review.generation.exception.OpenRouterApiException;
import kr.moondeuk.api.review.generation.infrastructure.ai.EmbeddingConcurrencyLimiter;
import kr.moondeuk.api.review.generation.infrastructure.ai.GenerationRetry;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.core.task.SyncTaskExecutor;

class OpenRouterEmbeddingClientTest {

    static final ObjectMapper JSON = new ObjectMapper();
    static HttpServer server;
    static String baseUrl;
    static final List<JsonNode> bodies = new CopyOnWriteArrayList<>();
    static final AtomicReference<String> lastAuth = new AtomicReference<>();
    static final Deque<Integer> statusQueue = new ConcurrentLinkedDeque<>();
    static final AtomicLong delayMillis = new AtomicLong();
    // 응답 data 순서를 뒤집어 index 로 맞추는지 본다
    static final AtomicReference<Boolean> reversed = new AtomicReference<>(false);
    static final AtomicReference<String> fixedBody = new AtomicReference<>();

    @BeforeAll
    static void startServer() throws Exception {
        server = HttpServer.create(new InetSocketAddress(0), 0);
        server.createContext("/api/v1/embeddings", exchange -> {
            JsonNode body = JSON.readTree(exchange.getRequestBody().readAllBytes());
            bodies.add(body);
            lastAuth.set(exchange.getRequestHeaders().getFirst("Authorization"));
            Integer queued = statusQueue.pollFirst();
            int status = queued != null ? queued : 200;
            long delay = delayMillis.getAndSet(0);
            if (delay > 0) {
                try {
                    Thread.sleep(delay);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            byte[] response = (status == 200 ? successBody(body) : "{\"error\":{\"code\":" + status + ",\"message\":\"x\"}}")
                    .getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, response.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(response);
            } catch (IOException ignored) {
                // 타임아웃 테스트에서 클라이언트가 먼저 끊는다
            }
            exchange.close();
        });
        // 기본 실행기는 요청을 하나씩 처리한다 — 응답이 멈춘 요청 뒤의 재시도가 줄을 서지 않게 요청마다 스레드를 준다
        server.setExecutor(java.util.concurrent.Executors.newCachedThreadPool());
        server.start();
        baseUrl = "http://localhost:" + server.getAddress().getPort() + "/api/v1";
    }

    // 입력 i 의 벡터 = [입력 길이, 3, 4] — 길이로 순서를, 정규화로 단위 길이를 확인한다
    static String successBody(JsonNode request) {
        if (fixedBody.get() != null) {
            return fixedBody.get();
        }
        ObjectNode root = JSON.createObjectNode();
        ArrayNode data = root.putArray("data");
        JsonNode input = request.path("input");
        List<ObjectNode> items = new ArrayList<>();
        for (int i = 0; i < input.size(); i++) {
            ObjectNode item = JSON.createObjectNode();
            item.put("index", i);
            item.putArray("embedding").add(input.get(i).asText().length()).add(3).add(4);
            items.add(item);
        }
        if (reversed.get()) {
            java.util.Collections.reverse(items);
        }
        items.forEach(data::add);
        return root.toString();
    }

    @AfterAll
    static void stopServer() throws IOException {
        server.stop(0);
        OpenRouterTestRestClients.closeAll();
    }

    @BeforeEach
    void setUp() {
        bodies.clear();
        statusQueue.clear();
        delayMillis.set(0);
        reversed.set(false);
        fixedBody.set(null);
    }

    private static OpenRouterEmbeddingClient client(int batchSize, int maxRetries, Duration readTimeout) {
        OpenRouterProperties p = new OpenRouterProperties("test-key", baseUrl, null, null, null, null, 32, null, null, null);
        OpenRouterConfig config = new OpenRouterConfig();
        return new OpenRouterEmbeddingClient(
                config.openRouterEmbeddingRestClient(OpenRouterTestRestClients.httpClient(p), p, readTimeout), p,
                " openai/text-embedding-3-small ", batchSize, 0, 8, new SyncTaskExecutor(),
                new EmbeddingConcurrencyLimiter(4), new GenerationRetry(maxRetries, Duration.ZERO, new SimpleMeterRegistry()),
                new SimpleMeterRegistry());
    }

    private static OpenRouterEmbeddingClient client(int batchSize) {
        return client(batchSize, 0, Duration.ofSeconds(5));
    }

    private static String text(int length) {
        return "가".repeat(length);
    }

    @Nested
    class 묶음_호출 {

        @Test
        void 문장을_묶음_크기로_나눠_보내고_입력_순서대로_돌려준다() {
            // given — 길이 1..250 인 문장 250개, 묶음 100
            List<String> texts = IntStream.rangeClosed(1, 250).mapToObj(OpenRouterEmbeddingClientTest::text).toList();

            // when
            List<float[]> vectors = client(100).embedAll(texts);

            // then — 요청 3건(100·100·50), 벡터는 입력 순서
            assertThat(bodies).hasSize(3);
            assertThat(bodies).extracting(b -> b.path("input").size()).containsExactly(100, 100, 50);
            assertThat(bodies.get(0).path("model").asText()).isEqualTo("openai/text-embedding-3-small");
            assertThat(lastAuth.get()).isEqualTo("Bearer test-key");
            assertThat(vectors).hasSize(250);
            for (int i = 0; i < 250; i++) {
                double norm = Math.sqrt((i + 1) * (i + 1) + 25.0);
                assertThat((double) vectors.get(i)[0]).isCloseTo((i + 1) / norm, within(1e-4));
            }
        }

        @Test
        void 응답_data_순서가_달라도_index_로_맞춘다() {
            // given
            reversed.set(true);

            // when
            List<float[]> vectors = client(100).embedAll(List.of(text(1), text(2), text(3)));

            // then
            assertThat(vectors.get(0)[0]).isLessThan(vectors.get(1)[0]);
            assertThat(vectors.get(1)[0]).isLessThan(vectors.get(2)[0]);
        }

        @Test
        void 벡터를_단위_길이로_맞춘다() {
            // when
            float[] vector = client(100).embed(text(12));

            // then — [12, 3, 4] → 길이 13
            assertThat((double) vector[0]).isCloseTo(12 / 13.0, within(1e-6));
            assertThat((double) vector[1]).isCloseTo(3 / 13.0, within(1e-6));
            assertThat((double) vector[2]).isCloseTo(4 / 13.0, within(1e-6));
        }

        @Test
        void 빈_입력_목록은_호출하지_않는다() {
            assertThat(client(100).embedAll(List.of())).isEmpty();
            assertThat(bodies).isEmpty();
        }
    }

    @Nested
    class 묶음_나누기 {

        @Test
        void 긴_입력은_문자_상한으로_자르고_빈_문자열은_공백으로_바꾼다() {
            // when
            List<List<String>> batches = OpenRouterEmbeddingClient.batches(List.of(text(5_000), "", "  "), 100);

            // then
            assertThat(batches).hasSize(1);
            assertThat(batches.get(0).get(0)).hasSize(OpenRouterEmbeddingClient.MAX_INPUT_CHARS);
            assertThat(batches.get(0).subList(1, 3)).containsExactly(" ", " ");
        }

        @Test
        void 문자_합이_상한을_넘으면_입력_수가_남아도_묶음을_끊는다() {
            // given — 4,000자 30개 = 12만 자 > 10만 자
            List<String> texts = IntStream.range(0, 30).mapToObj(i -> text(4_000)).toList();

            // when
            List<List<String>> batches = OpenRouterEmbeddingClient.batches(texts, 100);

            // then — 25개(10만 자) + 5개
            assertThat(batches).extracting(List::size).containsExactly(25, 5);
        }
    }

    @Nested
    class 실패와_재시도 {

        @Test
        void 스로틀_429_뒤_성공하면_다시_불러_결과를_돌려준다() {
            // given
            statusQueue.add(429);

            // when
            List<float[]> vectors = client(100, 2, Duration.ofSeconds(5)).embedAll(List.of(text(1), text(2)));

            // then
            assertThat(vectors).hasSize(2);
            assertThat(bodies).hasSize(2);
        }

        @Test
        void 응답이_멈추면_타임아웃_뒤_다시_부른다() {
            // given — 첫 요청만 타임아웃(300ms)보다 오래 걸린다
            delayMillis.set(1_500);

            // when
            List<float[]> vectors = client(100, 1, Duration.ofMillis(300)).embedAll(List.of(text(1)));

            // then
            assertThat(vectors).hasSize(1);
            assertThat(bodies).hasSize(2);
        }

        @Test
        void 재시도를_다_쓰면_OpenRouter_예외가_그대로_나온다() {
            // given
            statusQueue.add(429);
            statusQueue.add(429);

            // when & then
            assertThatThrownBy(() -> client(100, 1, Duration.ofSeconds(5)).embedAll(List.of(text(1))))
                    .isInstanceOfSatisfying(OpenRouterApiException.class,
                            e -> assertThat(e.statusCode()).isEqualTo(429));
            assertThat(bodies).hasSize(2);
        }

        @Test
        void 요청_오류_400_은_다시_부르지_않는다() {
            // given
            statusQueue.add(400);

            // when & then
            assertThatThrownBy(() -> client(100, 2, Duration.ofSeconds(5)).embedAll(List.of(text(1))))
                    .isInstanceOf(OpenRouterApiException.class);
            assertThat(bodies).hasSize(1);
        }

        @Test
        void 상태는_200_인데_벡터_수가_모자라면_서버_오류로_보고_다시_부른다() {
            // given — 본문에 오류만 실린 200
            fixedBody.set("{\"error\":{\"message\":\"upstream failed\"}}");

            // when & then — 재시도 1회까지 쓰고 실패
            assertThatThrownBy(() -> client(100, 1, Duration.ofSeconds(5)).embedAll(List.of(text(1))))
                    .isInstanceOfSatisfying(OpenRouterApiException.class,
                            e -> assertThat(e.statusCode()).isEqualTo(502));
            assertThat(bodies).hasSize(2);
        }
    }

    @Nested
    class 기동_검사 {

        @Test
        void 키가_없으면_기동을_거부한다() {
            OpenRouterProperties p = new OpenRouterProperties("", baseUrl, null, null, null, null, 32, null, null, null);
            assertThatThrownBy(() -> new OpenRouterEmbeddingClient(null, p, "m", 100, 0, 8, new SyncTaskExecutor(),
                    new EmbeddingConcurrencyLimiter(4), new GenerationRetry(0, Duration.ZERO, new SimpleMeterRegistry()),
                    new SimpleMeterRegistry()))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("OPENROUTER_API_KEY");
        }
    }
}
