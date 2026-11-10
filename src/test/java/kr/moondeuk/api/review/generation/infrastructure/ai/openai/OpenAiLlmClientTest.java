package kr.moondeuk.api.review.generation.infrastructure.ai.openai;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.api.trace.Tracer;
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;
import kr.moondeuk.api.review.generation.application.dto.ConceptExtraction;
import kr.moondeuk.api.review.generation.application.dto.SegmentImportance;
import kr.moondeuk.api.review.generation.exception.EmptyQuizSourceException;
import kr.moondeuk.api.review.generation.exception.OpenAiApiException;
import kr.moondeuk.api.review.generation.exception.QuizJsonParseException;
import kr.moondeuk.api.review.generation.infrastructure.ai.LlmSchemas;
import kr.moondeuk.api.review.generation.infrastructure.S3.S3ContentReader;
import kr.moondeuk.api.review.generation.infrastructure.S3.S3DocumentUrlSigner;
import kr.moondeuk.api.review.generation.infrastructure.ai.GenerationRetry;
import kr.moondeuk.api.review.generation.infrastructure.ai.LlmSpanMetadata;
import kr.moondeuk.api.review.generation.infrastructure.ai.QuizPromptProvider;
import kr.moondeuk.api.review.quiz.domain.QuizCommand;
import kr.moondeuk.api.review.quiz.exception.NoValidQuizException;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

// OpenAI Responses API 호출 — 요청 모양·응답 파싱·오류 매핑·스팬 계측을 로컬 HttpServer 스텁으로 검증한다
class OpenAiLlmClientTest {

    static HttpServer server;
    static String baseUrl;
    static final AtomicReference<String> lastBody = new AtomicReference<>();
    static final AtomicReference<String> lastAuth = new AtomicReference<>();
    static final AtomicReference<Integer> status = new AtomicReference<>(200);
    static final AtomicReference<String> responseBody = new AtomicReference<>("{}");
    static final AtomicInteger requests = new AtomicInteger();
    // 느린 응답 스텁 — 헤더를 먼저 보내고 본문을 늦게 보내거나(slow-body), 헤더 자체를 늦게 보낸다(slow-headers)
    static final AtomicInteger slowRequests = new AtomicInteger();
    // 요청별 상태 코드 큐 — 비어 있으면 status 를 쓴다. 재시도(첫 요청 429 → 다음 200)를 흉내 낸다
    static final Deque<Integer> statusQueue = new ConcurrentLinkedDeque<>();
    // 오류 응답에 실을 Retry-After 헤더 — null 이면 보내지 않는다 (DEV-610)
    static final AtomicReference<String> retryAfterHeader = new AtomicReference<>();
    // 노션 이미지 첨부 상한 — 운영 ImageDeliveryConfig 기본과 같은 20장 (Bedrock 과 같은 상한을 공유)
    static final kr.moondeuk.api.content.domain.ImageDeliveryLimits LIMITS =
            new kr.moondeuk.api.content.domain.ImageDeliveryLimits(8000, 3_932_160L, 20);
    static final GenerationRetry NO_RETRY = new GenerationRetry(0, Duration.ZERO, new SimpleMeterRegistry());

    static final ObjectMapper JSON = new ObjectMapper();
    static final LlmSpanMetadata LANGSMITH_METADATA =
            new LlmSpanMetadata("langsmith.metadata.", Map.of("ls_provider", "amazon_bedrock"));

    private final InMemorySpanExporter spanExporter = InMemorySpanExporter.create();
    private final Tracer tracer = SdkTracerProvider.builder()
            .addSpanProcessor(SimpleSpanProcessor.create(spanExporter))
            .build()
            .get("test");
    private final QuizPromptProvider promptProvider = mock(QuizPromptProvider.class);
    private final S3ContentReader s3ContentReader = mock(S3ContentReader.class);
    // 문서 서명 URL — 기본은 꺼짐(빈 값)이라 기존 base64 첨부 검증이 그대로 돈다. 서명 경로 테스트만 값을 넣는다
    private final AtomicReference<String> signedUrl = new AtomicReference<>();
    private final S3DocumentUrlSigner documentUrlSigner = url -> java.util.Optional.ofNullable(signedUrl.get());

    @BeforeAll
    static void startServer() throws Exception {
        server = HttpServer.create(new InetSocketAddress(0), 0);
        server.createContext("/v1/responses", exchange -> {
            requests.incrementAndGet();
            lastBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            lastAuth.set(exchange.getRequestHeaders().getFirst("Authorization"));
            Integer queued = statusQueue.pollFirst();
            String retryAfter = retryAfterHeader.get();
            if (retryAfter != null) {
                exchange.getResponseHeaders().add("Retry-After", retryAfter);
            }
            respond(exchange, queued != null ? queued : status.get(),
                    responseBody.get().getBytes(StandardCharsets.UTF_8));
        });
        server.createContext("/slow-body/responses", exchange -> {
            slowRequests.incrementAndGet();
            exchange.getRequestBody().readAllBytes();
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, 0);  // chunked — 헤더는 지금, 본문은 나중
            exchange.getResponseBody().flush();
            sleepQuietly(1500);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(completed("늦은 본문", 1, 1, 0).getBytes(StandardCharsets.UTF_8));
            } catch (IOException ignored) {
                // 클라이언트가 먼저 끊는다
            }
            exchange.close();
        });
        server.createContext("/slow-headers/responses", exchange -> {
            slowRequests.incrementAndGet();
            exchange.getRequestBody().readAllBytes();
            sleepQuietly(1500);
            try {
                respond(exchange, 200, completed("늦은 헤더", 1, 1, 0).getBytes(StandardCharsets.UTF_8));
            } catch (IOException ignored) {
                // 클라이언트가 먼저 끊는다
            }
        });
        server.start();
        baseUrl = "http://localhost:" + server.getAddress().getPort() + "/v1";
    }

    static void sleepQuietly(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    static void respond(HttpExchange exchange, int code, byte[] body) throws IOException {
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(code, body.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(body);
        }
        exchange.close();
    }

    @AfterAll
    static void stopServer() throws IOException {
        server.stop(0);
        OpenAiTestRestClients.closeAll();
    }

    @BeforeEach
    void setUp() {
        status.set(200);
        statusQueue.clear();
        retryAfterHeader.set(null);
        slowRequests.set(0);
        lastBody.set(null);
        lastAuth.set(null);
        when(promptProvider.systemPrompt()).thenReturn("system-prompt");
        when(promptProvider.userPrompt("")).thenReturn("user-prompt");
    }

    private OpenAiLlmClient client(String apiKey, boolean captureContent) {
        return client(apiKey, captureContent, "low");
    }

    private OpenAiLlmClient client(String apiKey, boolean captureContent, String reasoningEffort) {
        return client(apiKey, captureContent, reasoningEffort, NO_RETRY);
    }

    private OpenAiLlmClient client(GenerationRetry retry) {
        return client("test-key", false, "low", retry);
    }

    // RestClient 는 운영과 같은 OpenAiConfig 조립(Apache 풀, 자동 재시도 끔)으로 만든다 — 기본 빌더는 Apache 자동 재시도가 켜져
    // 429 를 스스로 1초 뒤 재요청하므로(HttpRequestRetryExec) GenerationRetry 검증이 가려진다
    private OpenAiLlmClient client(String apiKey, boolean captureContent, String reasoningEffort,
                                   GenerationRetry retry) {
        OpenAiProperties properties = new OpenAiProperties(apiKey, baseUrl, Duration.ofSeconds(5),
                Duration.ofSeconds(5), 16384, reasoningEffort, null);
        return new OpenAiLlmClient(OpenAiTestRestClients.create(properties), properties,
                promptProvider, s3ContentReader, documentUrlSigner, tracer, LANGSMITH_METADATA, captureContent, LIMITS, retry);
    }

    private OpenAiLlmClient client() {
        return client("test-key", false);
    }

    // Responses API 응답 — reasoning 항목이 먼저 오고 message 가 뒤따른다(실측 모양)
    private static String completed(String text, int in, int out, int reasoning) {
        return """
                {"id": "resp_1", "status": "completed", "model": "gpt-x", "error": null, "incomplete_details": null,
                 "output": [{"type": "reasoning", "id": "rs_1", "summary": []},
                            {"type": "message", "id": "msg_1", "role": "assistant",
                             "content": [{"type": "output_text", "text": %s, "annotations": []}]}],
                 "usage": {"input_tokens": %d, "output_tokens": %d, "total_tokens": %d,
                           "output_tokens_details": {"reasoning_tokens": %d}}}
                """.formatted(quote(text), in, out, in + out, reasoning);
    }

    private static String incomplete(String text, String reason) {
        return """
                {"status": "incomplete", "incomplete_details": {"reason": "%s"},
                 "output": [{"type": "message", "content": [{"type": "output_text", "text": %s}]}],
                 "usage": {"input_tokens": 5, "output_tokens": 7, "total_tokens": 12}}
                """.formatted(reason, quote(text));
    }

    private static String quote(String text) {
        try {
            return JSON.writeValueAsString(text);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static final String QUIZ_JSON =
            "{\"quizzes\":[{\"question\":\"3+4는?\",\"answer\":\"7\",\"choices\":[\"5\",\"6\",\"7\",\"8\"]}]}";

    private JsonNode body() throws Exception {
        return JSON.readTree(lastBody.get());
    }

    private SpanData span() {
        List<SpanData> spans = spanExporter.getFinishedSpanItems();
        assertThat(spans).hasSize(1);
        return spans.get(0);
    }

    @Test
    void 생성_요청은_접두사를_벗긴_모델과_strict_json_schema를_보낸다() throws Exception {
        responseBody.set(completed(QUIZ_JSON, 85, 263, 170));

        List<QuizCommand> quizzes = client().generateQuizCommandsFromMarkdown("openai:gpt-6.1-sol", "# 자료\n본문", "정확히 1문제");

        assertThat(quizzes).hasSize(1);
        assertThat(quizzes.get(0).answer()).isEqualTo("7");
        assertThat(lastAuth.get()).isEqualTo("Bearer test-key");
        JsonNode body = body();
        assertThat(body.get("model").asText()).isEqualTo("gpt-6.1-sol");
        assertThat(body.get("max_output_tokens").asInt()).isEqualTo(16384);
        // 학습 자료가 OpenAI 쪽에 보관되지 않도록 — Responses API 기본값(store=true, 30일 보관)을 끈다
        assertThat(body.get("store").asBoolean(true)).isFalse();
        // reasoning 토큰이 출력의 40% 를 차지해 지연을 2배로 만든다 — 기본 low (실측: sol 생성 10.6s → 5.9s)
        assertThat(body.get("reasoning").get("effort").asText()).isEqualTo("low");
        assertThat(body.get("input").get(0).get("role").asText()).isEqualTo("system");
        assertThat(body.get("input").get(0).get("content").asText()).isEqualTo("system-prompt");
        assertThat(body.get("input").get(1).get("role").asText()).isEqualTo("user");
        assertThat(body.get("input").get(1).get("content").asText())
                .startsWith("# 자료\n본문").contains("user-prompt").endsWith("정확히 1문제");
        JsonNode format = body.get("text").get("format");
        assertThat(format.get("type").asText()).isEqualTo("json_schema");
        assertThat(format.get("name").asText()).isEqualTo("quizzes");
        assertThat(format.get("strict").asBoolean()).isTrue();
        assertThat(format.get("schema").get("required").get(0).asText()).isEqualTo("quizzes");
        assertThat(format.get("schema").get("additionalProperties").asBoolean()).isFalse();
    }

    @Test
    void reasoning_항목을_건너뛰고_message의_output_text를_파싱하며_스팬에_사용량을_남긴다() {
        responseBody.set(completed(QUIZ_JSON, 85, 263, 170));

        client().generateQuizCommandsFromMarkdown("openai:gpt-6.1-sol", "본문", null);

        SpanData span = span();
        assertThat(span.getName()).isEqualTo("quizzes gpt-6.1-sol");
        assertThat(span.getAttributes().get(AttributeKey.stringKey("gen_ai.system"))).isEqualTo("openai");
        assertThat(span.getAttributes().get(AttributeKey.stringKey("gen_ai.operation.name"))).isEqualTo("chat");
        assertThat(span.getAttributes().get(AttributeKey.stringKey("gen_ai.request.model"))).isEqualTo("gpt-6.1-sol");
        assertThat(span.getAttributes().get(AttributeKey.longKey("gen_ai.request.max_tokens"))).isEqualTo(16384L);
        assertThat(span.getAttributes().get(AttributeKey.longKey("gen_ai.usage.input_tokens"))).isEqualTo(85L);
        assertThat(span.getAttributes().get(AttributeKey.longKey("gen_ai.usage.output_tokens"))).isEqualTo(263L);
        assertThat(span.getAttributes().get(AttributeKey.longKey("gen_ai.usage.total_tokens"))).isEqualTo(348L);
        assertThat(span.getAttributes().get(AttributeKey.stringKey("gen_ai.response.finish_reasons"))).isEqualTo("completed");
        assertThat(span.getAttributes().get(AttributeKey.longKey("langsmith.metadata.reasoning_tokens"))).isEqualTo(170L);
        assertThat(span.getAttributes().get(AttributeKey.stringKey("langsmith.metadata.ls_provider"))).isEqualTo("openai");
        assertThat(span.getAttributes().get(AttributeKey.longKey("langsmith.metadata.quiz_count"))).isEqualTo(1L);
        assertThat(span.getAttributes().get(AttributeKey.longKey("langsmith.metadata.quiz_dropped_count"))).isEqualTo(0L);
        assertThat(span.getAttributes().get(AttributeKey.stringKey("gen_ai.prompt"))).isNull();
        assertThat(span.getAttributes().get(AttributeKey.stringKey("gen_ai.completion"))).isNull();
    }

    @Test
    void 요약은_평문으로_요청하고_호출자_상한을_쓰며_상한에_잘리면_마지막_줄까지만_남긴다() throws Exception {
        responseBody.set(incomplete("- 줄1\n- 줄2\n- 잘린 꼬", "max_output_tokens"));

        String summary = client().summarize("openai:gpt-6-luna", "sys", "usr", 500);

        assertThat(summary).isEqualTo("- 줄1\n- 줄2");
        JsonNode body = body();
        assertThat(body.get("model").asText()).isEqualTo("gpt-6-luna");
        assertThat(body.get("max_output_tokens").asInt()).isEqualTo(500);
        assertThat(body.has("text")).isFalse();
        assertThat(body.get("input").get(0).get("content").asText()).isEqualTo("sys");
        assertThat(body.get("input").get(1).get("content").asText()).isEqualTo("usr");
        assertThat(span().getAttributes().get(AttributeKey.stringKey("gen_ai.response.finish_reasons")))
                .isEqualTo("max_output_tokens");
    }

    @Test
    void 요약_텍스트가_없으면_EMPTY_SUMMARY_예외다() {
        responseBody.set("""
                {"status": "completed", "output": [{"type": "reasoning", "summary": []}],
                 "usage": {"input_tokens": 1, "output_tokens": 1, "total_tokens": 2}}
                """);

        assertThatThrownBy(() -> client().summarize("openai:gpt-6-luna", "sys", "usr", 100))
                .isInstanceOf(OpenAiApiException.class)
                .hasMessageContaining("EMPTY_SUMMARY");
        assertThat(span().getStatus().getStatusCode()).isEqualTo(StatusCode.ERROR);
    }

    @Test
    void 구조화_응답에_텍스트가_없으면_NoValidQuiz_예외고_잘린_JSON은_파싱_예외다() {
        responseBody.set("""
                {"status": "completed", "output": [], "usage": {"input_tokens": 1, "output_tokens": 0, "total_tokens": 1}}
                """);
        assertThatThrownBy(() -> client().generateQuizCommandsFromMarkdown("openai:gpt-6.1-sol", "본문", null))
                .isInstanceOf(NoValidQuizException.class);

        responseBody.set(incomplete("{\"quizzes\": [{\"question\": \"q", "max_output_tokens"));
        assertThatThrownBy(() -> client().generateQuizCommandsFromMarkdown("openai:gpt-6.1-sol", "본문", null))
                .isInstanceOf(QuizJsonParseException.class)
                .hasMessageContaining("max_output_tokens");
    }

    @Test
    void reasoning_effort를_비우면_요청에_싣지_않고_값이_있으면_모든_호출에_싣는다() throws Exception {
        responseBody.set(completed("요약", 3, 4, 0));

        client("test-key", false, "").summarize("openai:gpt-6-luna", "sys", "usr", 100);
        assertThat(body().has("reasoning")).isFalse();

        client("test-key", false, " medium ").summarize("openai:gpt-6-luna", "sys", "usr", 100);
        assertThat(body().get("reasoning").get("effort").asText()).isEqualTo("medium");
    }

    @Test
    void 빈_마크다운은_호출_없이_EmptyQuizSource_예외다() {
        int before = requests.get();

        assertThatThrownBy(() -> client().generateQuizCommandsFromMarkdown("openai:gpt-6.1-sol", "  \n", null))
                .isInstanceOf(EmptyQuizSourceException.class);
        assertThat(requests.get()).isEqualTo(before);
    }

    @Test
    void HTTP_429_의_Retry_After_헤더를_예외에_담는다() {
        status.set(429);
        retryAfterHeader.set("7");
        responseBody.set("""
                {"error": {"message": "Rate limit reached", "type": "rate_limit_error", "code": "rate_limit_exceeded"}}
                """);

        assertThatThrownBy(() -> client().summarize("openai:gpt-6-luna", "sys", "usr", 100))
                .isInstanceOfSatisfying(OpenAiApiException.class,
                        e -> assertThat(e.retryAfter()).contains(Duration.ofSeconds(7)));
    }

    @Test
    void Retry_After_가_없으면_예외의_retryAfter_도_비어_있다() {
        status.set(503);
        responseBody.set("""
                {"error": {"message": "overloaded", "type": "server_error", "code": "server_error"}}
                """);

        assertThatThrownBy(() -> client().summarize("openai:gpt-6-luna", "sys", "usr", 100))
                .isInstanceOfSatisfying(OpenAiApiException.class, e -> assertThat(e.retryAfter()).isEmpty());
    }

    @Test
    void HTTP_오류는_OpenAiApiException으로_감싸고_스팬을_오류로_남긴다() {
        status.set(429);
        responseBody.set("""
                {"error": {"message": "Rate limit reached", "type": "rate_limit_error", "code": "rate_limit_exceeded"}}
                """);

        assertThatThrownBy(() -> client().summarize("openai:gpt-6-luna", "sys", "usr", 100))
                .isInstanceOf(OpenAiApiException.class)
                .hasMessageContaining("rate_limit_exceeded")
                .hasMessageContaining("HTTP 429")
                .hasMessageNotContaining("Rate limit reached");
        SpanData span = span();
        assertThat(span.getStatus().getStatusCode()).isEqualTo(StatusCode.ERROR);
        assertThat(span.getAttributes().get(AttributeKey.stringKey("error.type"))).isEqualTo("OpenAiApiException");
        assertThat(span.getAttributes().get(AttributeKey.longKey("langsmith.metadata.http_status"))).isEqualTo(429L);
    }

    @Test
    void API_키가_비어_있으면_호출_전에_설정_예외다() {
        int before = requests.get();

        assertThatThrownBy(() -> client("", false).summarize("openai:gpt-6-luna", "sys", "usr", 100))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("OPENAI_API_KEY");
        assertThatThrownBy(() -> client("${OPENAI_API_KEY}", false).summarize("openai:gpt-6-luna", "sys", "usr", 100))
                .isInstanceOf(IllegalStateException.class);
        assertThat(requests.get()).isEqualTo(before);
        assertThat(spanExporter.getFinishedSpanItems()).isEmpty();
    }

    // ── 통째 생성(WHOLE_FILE·PDF 슬라이스)·폴더 제목 — DEV-596 에서 OpenAI 로도 라우팅된다 ──

    private JsonNode userContent() throws Exception {
        return JSON.readTree(lastBody.get()).path("input").get(1).path("content");
    }

    @Test
    void 통째_생성은_pdf를_input_file로_첨부하고_지시문을_뒤에_싣는다() throws Exception {
        when(s3ContentReader.download("https://s3/member/m1/note.pdf")).thenReturn(PDF);
        responseBody.set(completed(QUIZ_JSON, 10, 5, 0));

        List<QuizCommand> quizzes = client().generateQuizCommands("openai:gpt-6-luna",
                kr.moondeuk.api.review.generation.infrastructure.ai.QuizSourceDocument.withoutImages(
                        "https://s3/member/m1/note.pdf"), "");

        assertThat(quizzes).hasSize(1);
        JsonNode body = JSON.readTree(lastBody.get());
        assertThat(body.path("model").asText()).isEqualTo("gpt-6-luna");
        assertThat(body.at("/text/format/name").asText()).isEqualTo("quizzes");
        JsonNode content = userContent();
        assertThat(content).hasSize(2);
        assertThat(content.get(0).path("type").asText()).isEqualTo("input_file");
        assertThat(content.get(0).path("filename").asText()).isEqualTo("note.pdf");
        assertThat(content.get(0).path("file_data").asText()).startsWith("data:application/pdf;base64,");
        assertThat(content.get(1).path("type").asText()).isEqualTo("input_text");
        assertThat(content.get(1).path("text").asText()).isEqualTo("user-prompt");
    }

    @Test
    void 통째_생성은_doc을_msword_MIME으로_첨부한다() throws Exception {
        byte[] doc = getClass().getResourceAsStream("/fixtures/sample.doc").readAllBytes();
        when(s3ContentReader.download("https://s3/member/m1/legacy.doc")).thenReturn(doc);
        responseBody.set(completed(QUIZ_JSON, 10, 5, 0));

        client().generateQuizCommands("openai:gpt-6-luna",
                kr.moondeuk.api.review.generation.infrastructure.ai.QuizSourceDocument.withoutImages(
                        "https://s3/member/m1/legacy.doc"), "");

        assertThat(userContent().get(0).path("file_data").asText()).startsWith("data:application/msword;base64,");
    }

    @Test
    void 노션_마크다운은_본문을_텍스트로_싣고_이미지는_input_image로_붙이며_참조를_번호로_바꾼다() throws Exception {
        String md = "# 노트\n![도표](https://s3/img/a.png)\n본문\n![기타](https://s3/img/b.bin)";
        when(s3ContentReader.download("https://s3/member/m1/page.md")).thenReturn(md.getBytes(StandardCharsets.UTF_8));
        when(s3ContentReader.download("https://s3/img/a.png")).thenReturn(new byte[]{1, 2, 3});
        responseBody.set(completed(QUIZ_JSON, 10, 5, 0));
        var source = new kr.moondeuk.api.review.generation.infrastructure.ai.QuizSourceDocument(
                "https://s3/member/m1/page.md", List.of(
                new kr.moondeuk.api.review.generation.infrastructure.ai.QuizSourceImage(
                        "https://s3/img/a.png", kr.moondeuk.api.content.domain.ImageType.PNG, 3, 0, false),
                new kr.moondeuk.api.review.generation.infrastructure.ai.QuizSourceImage(
                        "https://s3/img/b.bin", kr.moondeuk.api.content.domain.ImageType.OTHER, 3, 1, false)));

        client().generateQuizCommands("openai:gpt-6-luna", source, "");

        // 문서 → 이미지 → 지시문 순서(Bedrock 과 같다). 모델은 S3 URL 을 못 열므로 첨부 번호로 치환, OTHER 는 미첨부 표기
        JsonNode content = userContent();
        assertThat(content).hasSize(3);
        assertThat(content.get(0).path("type").asText()).isEqualTo("input_text");
        assertThat(content.get(0).path("text").asText())
                .contains("![도표][이미지 1]").contains("![기타][이미지 2 · 미첨부]").doesNotContain("https://s3/img");
        assertThat(content.get(1).path("type").asText()).isEqualTo("input_image");
        assertThat(content.get(1).path("image_url").asText()).startsWith("data:image/png;base64,");
        assertThat(content.get(2).path("text").asText()).isEqualTo("user-prompt");
    }

    @Test
    void 빈_문서는_OpenAI를_부르지_않고_EmptyQuizSource로_실패한다() {
        when(s3ContentReader.download("https://s3/member/m1/blank.md")).thenReturn("  \n ".getBytes(StandardCharsets.UTF_8));
        int before = requests.get();

        assertThatThrownBy(() -> client().generateQuizCommands("openai:gpt-6-luna",
                kr.moondeuk.api.review.generation.infrastructure.ai.QuizSourceDocument.withoutImages(
                        "https://s3/member/m1/blank.md"), ""))
                .isInstanceOf(EmptyQuizSourceException.class);
        assertThat(requests.get()).isEqualTo(before);
    }

    @Test
    void 통째_생성_재시도는_문서를_다시_내려받지_않는다() {
        when(s3ContentReader.download("https://s3/member/m1/note.pdf")).thenReturn(PDF);
        statusQueue.add(429);
        responseBody.set(completed(QUIZ_JSON, 10, 5, 0));
        SimpleMeterRegistry registry = new SimpleMeterRegistry();

        List<QuizCommand> quizzes = client(new GenerationRetry(2, Duration.ZERO, registry)).generateQuizCommands(
                "openai:gpt-6-luna",
                kr.moondeuk.api.review.generation.infrastructure.ai.QuizSourceDocument.withoutImages(
                        "https://s3/member/m1/note.pdf"), "");

        assertThat(quizzes).hasSize(1);
        org.mockito.Mockito.verify(s3ContentReader, org.mockito.Mockito.times(1)).download("https://s3/member/m1/note.pdf");
        assertThat(registry.counter("quiz.generation.retried", "operation", "generate", "reason", "throttle").count())
                .isEqualTo(1);
    }

    @Test
    void 폴더_제목은_구조화_출력으로_받아_제목을_돌려준다() throws Exception {
        responseBody.set(completed("{\"title\": \"운영체제 스케줄링\"}", 10, 5, 0));

        String title = client().generateFolderTitle("openai:gpt-6-luna", "title-system", "- 질문1");

        assertThat(title).isEqualTo("운영체제 스케줄링");
        JsonNode body = JSON.readTree(lastBody.get());
        assertThat(body.path("model").asText()).isEqualTo("gpt-6-luna");
        assertThat(body.at("/text/format/name").asText()).isEqualTo("folder_title");
        // reasoning 토큰도 출력 상한에 포함되므로 Bedrock 의 256 보다 넉넉히 준다
        assertThat(body.path("max_output_tokens").asInt()).isGreaterThanOrEqualTo(1024);
    }

    private static final String SLICE_URL = "https://bucket.s3.amazonaws.com/member/m1/slices/doc%20a.pdf?X-Amz-Signature=1";
    private static final byte[] PDF = "%PDF-1.4 tiny".getBytes(StandardCharsets.UTF_8);

    @Test
    void 전사는_S3_PDF를_input_file로_첨부하고_호출자_상한과_전사_스키마로_요청한다() throws Exception {
        // given
        when(s3ContentReader.download(SLICE_URL)).thenReturn(PDF);
        responseBody.set(completed("{\"pages\":[{\"state\":\"SUCCESS\",\"content\":\"전사된 텍스트\"}]}", 55, 16, 0));

        // when
        String text = client().transcribeDocument("openai:gpt-6-luna", SLICE_URL, "sys", "usr", 4096);

        // then
        assertThat(text).isEqualTo("<<<PAGE>>>\n전사된 텍스트");
        JsonNode body = body();
        assertThat(body.get("model").asText()).isEqualTo("gpt-6-luna");
        assertThat(body.get("max_output_tokens").asInt()).isEqualTo(4096);
        JsonNode format = body.at("/text/format");
        assertThat(format.get("type").asText()).isEqualTo("json_schema");
        assertThat(format.get("name").asText()).isEqualTo("transcription");
        assertThat(format.get("strict").asBoolean()).isTrue();
        JsonNode content = body.get("input").get(1).get("content");
        assertThat(content.isArray()).isTrue();
        assertThat(content.get(0).get("type").asText()).isEqualTo("input_file");
        assertThat(content.get(0).get("filename").asText()).isEqualTo("doc a.pdf");
        String fileData = content.get(0).get("file_data").asText();
        assertThat(fileData).startsWith("data:application/pdf;base64,");
        assertThat(java.util.Base64.getDecoder().decode(fileData.substring("data:application/pdf;base64,".length()))).isEqualTo(PDF);
        assertThat(content.get(1).get("type").asText()).isEqualTo("input_text");
        assertThat(content.get(1).get("text").asText()).isEqualTo("usr");
        SpanData span = span();
        assertThat(span.getAttributes().get(AttributeKey.stringKey("langsmith.metadata.document_name"))).isEqualTo("doc a.pdf");
        assertThat(span.getAttributes().get(AttributeKey.longKey("langsmith.metadata.document_size_bytes"))).isEqualTo((long) PDF.length);
        assertThat(span.getAttributes().get(AttributeKey.stringKey("langsmith.metadata.document_delivery"))).isEqualTo("base64");
    }

    @Test
    void 전사는_서명_URL이_있으면_file_url로_첨부하고_S3에서_내려받지_않는다() throws Exception {
        // given — 2026-11-05: base64 로 실으면 조각이 원본·base64·요청 JSON 으로 힙에 4~5배 오른다
        String signed = "https://bucket.s3.ap-northeast-2.amazonaws.com/member/m1/slices/doc%20a.pdf?X-Amz-Signature=abc";
        signedUrl.set(signed);
        responseBody.set(completed("{\"pages\":[{\"state\":\"SUCCESS\",\"content\":\"전사된 텍스트\"}]}", 55, 16, 0));

        // when
        String text = client().transcribeDocument("openai:gpt-6-luna", SLICE_URL, "sys", "usr", 4096);

        // then
        assertThat(text).isEqualTo("<<<PAGE>>>\n전사된 텍스트");
        JsonNode file = body().get("input").get(1).get("content").get(0);
        assertThat(file.get("type").asText()).isEqualTo("input_file");
        assertThat(file.get("file_url").asText()).isEqualTo(signed);
        assertThat(file.has("file_data")).isFalse();
        verify(s3ContentReader, never()).download(anyString());
        SpanData span = span();
        assertThat(span.getAttributes().get(AttributeKey.stringKey("langsmith.metadata.document_name"))).isEqualTo("doc a.pdf");
        assertThat(span.getAttributes().get(AttributeKey.stringKey("langsmith.metadata.document_delivery"))).isEqualTo("url");
        assertThat(span.getAttributes().get(AttributeKey.longKey("langsmith.metadata.document_size_bytes"))).isNull();
    }

    @Test
    void 전사_텍스트가_없으면_예외_없이_빈_문자열이다() {
        // given
        when(s3ContentReader.download(SLICE_URL)).thenReturn(PDF);
        responseBody.set("""
                {"status": "completed", "output": [], "usage": {"input_tokens": 1, "output_tokens": 0, "total_tokens": 1}}
                """);

        // when & then
        assertThat(client().transcribeDocument("openai:gpt-6-luna", SLICE_URL, "sys", "usr", 100)).isEmpty();
        assertThat(span().getStatus().getStatusCode()).isNotEqualTo(StatusCode.ERROR);
    }

    @Test
    void 전사가_상한에_잘려_JSON이_깨지면_content_를_뽑아_잇고_폴백을_스팬에_남긴다() {
        // given
        when(s3ContentReader.download(SLICE_URL)).thenReturn(PDF);
        responseBody.set(incomplete(
                "{\"pages\":[{\"state\":\"SUCCESS\",\"content\":\"1쪽\"},{\"state\":\"SUCCESS\",\"content\":\"2쪽 중간에서 잘",
                "max_output_tokens"));

        // when
        String text = client().transcribeDocument("openai:gpt-6-luna", SLICE_URL, "sys", "usr", 100);

        // then
        assertThat(text).isEqualTo("<<<PAGE>>>\n1쪽\n\n<<<PAGE>>>\n2쪽 중간에서 잘");
        SpanData span = span();
        assertThat(span.getAttributes().get(AttributeKey.stringKey("gen_ai.response.finish_reasons"))).isEqualTo("max_output_tokens");
        assertThat(span.getAttributes().get(AttributeKey.stringKey("langsmith.metadata.transcribe_fallback"))).isEqualTo("true");
        assertThat(span.getAttributes().get(AttributeKey.longKey("langsmith.metadata.transcribe_page_count"))).isEqualTo(2L);
    }

    @Test
    void 중요도_평가와_개념_추출은_각_스키마_이름으로_요청하고_파싱한다() throws Exception {
        responseBody.set(completed("{\"segments\":[{\"segment\":2,\"weight\":9,\"reason\":\"핵심\"}]}", 10, 20, 0));
        List<SegmentImportance> importance = client().rateSegments("openai:gpt-6.1-sol", "sys", "usr", 2);
        assertThat(importance).extracting(SegmentImportance::weight).containsExactly(0, 9);
        assertThat(body().get("text").get("format").get("name").asText()).isEqualTo("importance");

        responseBody.set(completed("{\"learningGoal\":\"목표\",\"concepts\":[\"A: a\",\"\"]}", 10, 20, 0));
        ConceptExtraction concepts = client().extractConcepts("openai:gpt-6.1-sol", "sys", "usr");
        assertThat(concepts.learningGoal()).isEqualTo("목표");
        assertThat(concepts.concepts()).containsExactly("A: a");
        assertThat(body().get("text").get("format").get("name").asText()).isEqualTo("concepts");
    }

    @Test
    void 구조화_호출은_넘긴_스키마_이름과_출력_상한으로_요청하고_응답_JSON_을_그대로_돌려준다() throws Exception {
        responseBody.set(completed("{\"groups\":[{\"name\":\"PCB\",\"definition\":\"d\",\"members\":[1,3]}]}", 10, 20, 0));

        String json = client().completeStructured("openai:gpt-6-luna", "sys", "usr", "concept_merge",
                LlmSchemas.CONCEPT_MERGE_SCHEMA, 777);

        assertThat(json).isEqualTo("{\"groups\":[{\"name\":\"PCB\",\"definition\":\"d\",\"members\":[1,3]}]}");
        assertThat(body().get("text").get("format").get("name").asText()).isEqualTo("concept_merge");
        assertThat(body().get("text").get("format").get("strict").asBoolean()).isTrue();
        assertThat(body().get("max_output_tokens").asInt()).isEqualTo(777);
    }

    @Test
    void 구조화_호출의_스팬_이름은_스키마_이름과_모델이다() {
        // given — 단계들(route·concept·generate·filter)이 모두 completeStructured 를 쓰므로 스키마 이름이 용도를 가른다
        responseBody.set(completed("{\"groups\":[]}", 10, 20, 0));

        // when
        client().completeStructured("openai:gpt-6-luna", "sys", "usr", "knowledge_type", LlmSchemas.CONCEPT_MERGE_SCHEMA, 777);

        // then
        assertThat(span().getName()).isEqualTo("knowledge_type gpt-6-luna");
    }

    @Test
    void 스키마_이름이_없는_호출의_스팬_이름은_호출_종류와_모델이다() {
        // given
        responseBody.set(completed("요약문", 3, 4, 0));

        // when
        client().summarize("openai:gpt-6-luna", "sys", "usr", 100);

        // then
        assertThat(span().getName()).isEqualTo("summarize gpt-6-luna");
    }

    @Test
    void 구조화_호출_응답에_텍스트가_없으면_종료_사유를_담은_파싱_예외() {
        responseBody.set(incomplete("", "max_output_tokens"));

        assertThatThrownBy(() -> client(NO_RETRY).completeStructured("openai:gpt-6-luna", "sys", "usr", "x",
                LlmSchemas.CONCEPT_MERGE_SCHEMA, 10))
                .isInstanceOf(QuizJsonParseException.class);
    }

    @Test
    void capture_content가_켜지면_prompt와_completion을_스팬에_남긴다() {
        responseBody.set(completed("요약문", 3, 4, 0));

        client("test-key", true).summarize("openai:gpt-6-luna", "sys", "usr", 100);

        SpanData span = span();
        assertThat(span.getAttributes().get(AttributeKey.stringKey("gen_ai.prompt"))).isEqualTo("sys\n\nusr");
        assertThat(span.getAttributes().get(AttributeKey.stringKey("gen_ai.completion"))).isEqualTo("요약문");
    }

    @Test
    void 스로틀_429_후_성공하면_재시도_1회로_결과를_돌려주고_계측된다() {
        // 운영 경로(DEV-590) — Bedrock 과 같은 GenerationRetry 규칙. 재시도는 같은 스팬 안에서 일어난다
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        statusQueue.add(429);
        responseBody.set(completed("요약 본문", 10, 5, 0));
        int before = requests.get();

        String result = client(new GenerationRetry(2, Duration.ZERO, registry))
                .summarize("openai:gpt-6-luna", "sys", "usr", 100);

        assertThat(result).isEqualTo("요약 본문");
        assertThat(requests.get() - before).isEqualTo(2);
        assertThat(registry.counter("quiz.generation.retried", "operation", "summarize", "reason", "throttle").count())
                .isEqualTo(1);
        assertThat(span().getStatus().getStatusCode()).isNotEqualTo(StatusCode.ERROR);
    }

    @Test
    void 절단된_생성_응답은_재시도_없이_파싱_실패로_끝난다() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        responseBody.set(incomplete("{\"quizzes\":[{\"question\":\"q", "max_output_tokens"));
        int before = requests.get();

        assertThatThrownBy(() -> client(new GenerationRetry(2, Duration.ZERO, registry))
                .generateQuizCommandsFromMarkdown("openai:gpt-6-luna", "# md", null))
                .isInstanceOf(QuizJsonParseException.class);
        assertThat(requests.get() - before).isEqualTo(1);
        assertThat(registry.counter("quiz.generation.retried", "operation", "generate", "reason", "json_parse").count())
                .isEqualTo(0);
    }

    @Test
    void 출력_상한을_reasoning_으로_다_써서_텍스트가_없는_개념_추출은_재시도하지_않는다() {
        // reasoning 이 max_output_tokens 를 다 쓰면 message 항목 없이 incomplete 가 온다 — 다시 불러도 같은 자리에서 잘리므로
        // 문서 전체 입력(최대 200k)을 재과금하지 않도록 중단 사유를 예외에 실어 GenerationRetry 의 절단 판정에 걸리게 한다
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        responseBody.set("""
                {"status": "incomplete", "incomplete_details": {"reason": "max_output_tokens"},
                 "output": [{"type": "reasoning", "id": "rs_1", "summary": []}],
                 "usage": {"input_tokens": 5, "output_tokens": 16384, "total_tokens": 16389,
                           "output_tokens_details": {"reasoning_tokens": 16384}}}
                """);
        int before = requests.get();

        assertThatThrownBy(() -> client(new GenerationRetry(2, Duration.ZERO, registry))
                .extractConcepts("openai:gpt-6-luna", "sys", "usr"))
                .isInstanceOf(QuizJsonParseException.class)
                .hasMessageContaining("max_output_tokens");
        assertThat(requests.get() - before).isEqualTo(1);
        assertThat(registry.counter("quiz.generation.retried", "operation", "extract_concepts", "reason", "json_parse")
                .count()).isEqualTo(0);
    }

    // 읽기 타임아웃 0.3초짜리 클라이언트를 느린 스텁 경로(slow-body·slow-headers)에 붙인다 — 운영과 같은 OpenAiConfig 조립(헤더 대기·본문 읽기 모두 readTimeout)
    private OpenAiLlmClient slowClient(String path, GenerationRetry retry) {
        String slowBase = baseUrl.replace("/v1", "/" + path);
        OpenAiProperties properties = new OpenAiProperties("test-key", slowBase, Duration.ofSeconds(5),
                Duration.ofMillis(300), 16384, "low", null);
        return new OpenAiLlmClient(OpenAiTestRestClients.create(properties), properties,
                promptProvider, s3ContentReader, documentUrlSigner, tracer, LANGSMITH_METADATA, false, LIMITS, retry);
    }

    private static String chainOf(Throwable thrown) {
        StringBuilder chain = new StringBuilder();
        for (Throwable t = thrown; t != null; t = t.getCause()) {
            chain.append(" <- ").append(t.getClass().getName()).append(": ").append(t.getMessage());
        }
        return chain.toString();
    }

    @Test
    void 헤더_대기_중_읽기_타임아웃은_재시도하지_않는다() {
        Throwable thrown = org.assertj.core.api.Assertions.catchThrowable(() ->
                slowClient("slow-headers", new GenerationRetry(2, Duration.ZERO, new SimpleMeterRegistry()))
                        .summarize("openai:gpt-6-luna", "sys", "usr", 100));
        assertThat(thrown).as(chainOf(thrown)).isInstanceOf(OpenAiApiException.class);
        assertThat(slowRequests.get()).as(chainOf(thrown)).isEqualTo(1);
    }

    @Test
    void 헤더를_받은_뒤_본문_읽기_타임아웃도_재시도하지_않는다() {
        // 비스트리밍 응답이 헤더만 오고 본문에서 멈추면 Spring 은 본문 스트림을 닫는다 — 그 뒤 읽기 오류도 타임아웃으로 봐야
        // 3분 읽기 타임아웃을 세 번 기다려 앱 폴링 상한(5분)을 넘기지 않는다 (DEV-590)
        Throwable thrown = org.assertj.core.api.Assertions.catchThrowable(() ->
                slowClient("slow-body", new GenerationRetry(2, Duration.ZERO, new SimpleMeterRegistry()))
                        .summarize("openai:gpt-6-luna", "sys", "usr", 100));
        assertThat(thrown).as(chainOf(thrown)).isInstanceOf(OpenAiApiException.class);
        assertThat(slowRequests.get()).as(chainOf(thrown)).isEqualTo(1);
    }
}
