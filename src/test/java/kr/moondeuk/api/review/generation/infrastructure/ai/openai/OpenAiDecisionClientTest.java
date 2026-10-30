package kr.moondeuk.api.review.generation.infrastructure.ai.openai;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import kr.moondeuk.api.review.generation.exception.OpenAiApiException;
import kr.moondeuk.api.review.generation.infrastructure.ai.DecisionClient.Choice;
import kr.moondeuk.api.review.generation.infrastructure.ai.DecisionClient.ChoiceDecision;
import kr.moondeuk.api.review.generation.infrastructure.ai.DecisionClient.ChoiceQuestion;
import kr.moondeuk.api.review.generation.infrastructure.ai.DecisionClient.ImagePart;
import kr.moondeuk.api.review.generation.infrastructure.ai.DecisionClient.TextPart;
import kr.moondeuk.api.review.generation.infrastructure.ai.GenerationRetry;

// OpenAI Decisions API 호출 — 요청 모양·응답 파싱(choice·refusal)·오류 매핑·재시도를 로컬 HttpServer 스텁으로 검증한다
class OpenAiDecisionClientTest {

    static HttpServer server;
    static String baseUrl;
    static final AtomicReference<String> lastBody = new AtomicReference<>();
    static final Deque<int[]> statuses = new ConcurrentLinkedDeque<>();
    static final AtomicReference<String> responseBody = new AtomicReference<>("{}");
    static final ObjectMapper JSON = new ObjectMapper();

    static final ChoiceQuestion QUESTION = new ChoiceQuestion("rotation", "회전 보정각?",
            List.of(new Choice("0", "정방향"), new Choice("90", "시계 90"), new Choice("unreadable", "판단 불가")));

    @BeforeAll
    static void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress(0), 0);
        server.createContext("/v1/decisions", exchange -> {
            lastBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            int[] queued = statuses.pollFirst();
            int code = queued == null ? 200 : queued[0];
            byte[] body = (code == 200 ? responseBody.get() : "{\"error\":{\"code\":\"boom\"}}")
                    .getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(code, body.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
            exchange.close();
        });
        server.start();
        baseUrl = "http://localhost:" + server.getAddress().getPort() + "/v1";
    }

    @AfterAll
    static void stopServer() throws IOException {
        server.stop(0);
        OpenAiTestRestClients.closeAll();
    }

    @BeforeEach
    void reset() {
        statuses.clear();
        lastBody.set(null);
    }

    private static OpenAiDecisionClient client(String apiKey, int maxRetries) {
        OpenAiProperties properties = new OpenAiProperties(apiKey, baseUrl, Duration.ofSeconds(5),
                Duration.ofSeconds(5), null, null, null);
        return new OpenAiDecisionClient(OpenAiTestRestClients.create(properties), properties,
                new GenerationRetry(maxRetries, Duration.ZERO, new SimpleMeterRegistry()));
    }

    @Test
    void choice_질문을_보내고_선택_확률_확신도_토큰을_받는다() throws IOException {
        // given — 2026-10-16 실측 응답 모양
        responseBody.set("""
                {"model":"gpt-6-luna","answers":[{"type":"choice","name":"rotation","choice":"90",
                  "probabilities":[{"value":"0","probability":0.1},{"value":"90","probability":0.85},
                  {"value":"unreadable","probability":0.05}],"confidence":0.7}],
                 "usage":{"input_tokens":382,"output_tokens":0,"total_tokens":382}}
                """);

        // when
        ChoiceDecision decision = client("test-key", 0).choose("openai:gpt-6-luna",
                List.of(new TextPart("문구"), new ImagePart("image/jpeg", new byte[]{1, 2, 3})), "high", QUESTION);

        // then
        assertThat(decision.choice()).isEqualTo("90");
        assertThat(decision.probabilityOf("90")).isEqualTo(0.85);
        assertThat(decision.confidence()).isEqualTo(0.7);
        assertThat(decision.inputTokens()).isEqualTo(382);
        assertThat(decision.refusal()).isNull();

        JsonNode body = JSON.readTree(lastBody.get());
        assertThat(body.path("model").asText()).isEqualTo("gpt-6-luna");
        JsonNode content = body.path("input").get(0).path("content");
        assertThat(body.path("input").get(0).path("role").asText()).isEqualTo("user");
        assertThat(content.get(0).path("type").asText()).isEqualTo("input_text");
        assertThat(content.get(1).path("type").asText()).isEqualTo("input_image");
        assertThat(content.get(1).path("image_url").asText()).isEqualTo("data:image/jpeg;base64,AQID");
        assertThat(content.get(1).path("detail").asText()).isEqualTo("high");
        JsonNode question = body.path("questions").get(0);
        assertThat(question.path("type").asText()).isEqualTo("choice");
        assertThat(question.path("name").asText()).isEqualTo("rotation");
        assertThat(question.path("choices")).hasSize(3);
        assertThat(question.path("choices").get(1).path("value").asText()).isEqualTo("90");
    }

    @Test
    void 거절은_choice_없이_사유를_남긴다() {
        responseBody.set("""
                {"answers":[{"type":"refusal","name":"rotation","refusal":"policy"}],"usage":{"input_tokens":10}}
                """);

        ChoiceDecision decision = client("test-key", 0).choose("gpt-6-luna", List.of(new TextPart("x")), null,
                QUESTION);

        assertThat(decision.choice()).isNull();
        assertThat(decision.refusal()).isEqualTo("policy");
        assertThat(decision.probabilities()).isEmpty();
    }

    @Test
    void 서버_오류는_재시도하고_4xx_는_즉시_OpenAiApiException() {
        responseBody.set("""
                {"answers":[{"type":"choice","name":"rotation","choice":"0","probabilities":[],"confidence":0.9}]}
                """);
        statuses.add(new int[]{500});
        assertThat(client("test-key", 1).choose("gpt-6-luna", List.of(), null, QUESTION).choice()).isEqualTo("0");

        statuses.add(new int[]{400});
        assertThatThrownBy(() -> client("test-key", 2).choose("gpt-6-luna", List.of(), null, QUESTION))
                .isInstanceOf(OpenAiApiException.class);
    }

    @Test
    void 키가_없으면_호출하지_않고_거부한다() {
        assertThatThrownBy(() -> client("", 0).choose("gpt-6-luna", List.of(), null, QUESTION))
                .isInstanceOf(IllegalStateException.class);
        assertThat(lastBody.get()).isNull();
    }
}
