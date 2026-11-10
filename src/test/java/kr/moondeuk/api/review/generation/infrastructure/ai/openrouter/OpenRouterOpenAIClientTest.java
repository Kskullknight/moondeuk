package kr.moondeuk.api.review.generation.infrastructure.ai.openrouter;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.api.trace.Tracer;
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;
import kr.moondeuk.api.content.domain.ImageDeliveryLimits;
import kr.moondeuk.api.content.domain.ImageType;
import kr.moondeuk.api.review.generation.application.dto.ConceptExtraction;
import kr.moondeuk.api.review.generation.exception.EmptyQuizSourceException;
import kr.moondeuk.api.review.generation.exception.OpenRouterApiException;
import kr.moondeuk.api.review.generation.exception.QuizJsonParseException;
import kr.moondeuk.api.review.generation.infrastructure.S3.S3ContentReader;
import kr.moondeuk.api.review.generation.infrastructure.S3.S3DocumentUrlSigner;
import kr.moondeuk.api.review.generation.infrastructure.ai.GenerationRetry;
import kr.moondeuk.api.review.generation.infrastructure.ai.LlmSchemas;
import kr.moondeuk.api.review.generation.infrastructure.ai.LlmSpanMetadata;
import kr.moondeuk.api.review.generation.infrastructure.ai.QuizPromptProvider;
import kr.moondeuk.api.review.generation.infrastructure.ai.QuizSourceDocument;
import kr.moondeuk.api.review.generation.infrastructure.ai.QuizSourceImage;
import kr.moondeuk.api.review.quiz.domain.QuizCommand;
import kr.moondeuk.api.review.quiz.exception.NoValidQuizException;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.Optional;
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

// OpenRouter Responses API 호출(DEV-700) — OpenAiLlmClient 와 같은 요청·응답 모양에 OpenRouter 고유 항목(업스트림 고정·PDF 파서 엔진·
// store 제거·업스트림 태그)을 더한 것을 로컬 HttpServer 스텁으로 검증한다.
class OpenRouterOpenAIClientTest {

    static HttpServer server;
    static String baseUrl;
    static final AtomicReference<String> lastBody = new AtomicReference<>();
    static final AtomicReference<String> lastAuth = new AtomicReference<>();
    static final AtomicReference<Integer> status = new AtomicReference<>(200);
    static final AtomicReference<String> responseBody = new AtomicReference<>("{}");
    static final AtomicInteger requests = new AtomicInteger();
    static final Deque<Integer> statusQueue = new ConcurrentLinkedDeque<>();
    static final AtomicReference<String> retryAfterHeader = new AtomicReference<>();
    static final ImageDeliveryLimits LIMITS = new ImageDeliveryLimits(8000, 3_932_160L, 20);
    static final GenerationRetry NO_RETRY = new GenerationRetry(0, Duration.ZERO, new SimpleMeterRegistry());

    static final ObjectMapper JSON = new ObjectMapper();
    static final LlmSpanMetadata LANGSMITH_METADATA =
            new LlmSpanMetadata("langsmith.metadata.", Map.of("ls_provider", "amazon_bedrock"));

    private static final String LUNA = "openrouter:openai/gpt-6-luna";
    private static final String SLICE_URL = "https://bucket.s3.amazonaws.com/member/m1/slices/doc%20a.pdf?X-Amz-Signature=1";
    private static final byte[] PDF = "%PDF-1.4 tiny".getBytes(StandardCharsets.UTF_8);
    private static final String QUIZ_JSON =
            "{\"quizzes\":[{\"question\":\"3+4는?\",\"answer\":\"7\",\"choices\":[\"5\",\"6\",\"7\",\"8\"]}]}";

    private final InMemorySpanExporter spanExporter = InMemorySpanExporter.create();
    private final Tracer tracer = SdkTracerProvider.builder()
            .addSpanProcessor(SimpleSpanProcessor.create(spanExporter))
            .build()
            .get("test");
    private final QuizPromptProvider promptProvider = mock(QuizPromptProvider.class);
    private final S3ContentReader s3ContentReader = mock(S3ContentReader.class);
    private final AtomicReference<String> signedUrl = new AtomicReference<>();
    private final S3DocumentUrlSigner documentUrlSigner = url -> Optional.ofNullable(signedUrl.get());

    @BeforeAll
    static void startServer() throws Exception {
        server = HttpServer.create(new InetSocketAddress(0), 0);
        server.createContext("/api/v1/responses", exchange -> {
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
        server.start();
        baseUrl = "http://localhost:" + server.getAddress().getPort() + "/api/v1";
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
        OpenRouterTestRestClients.closeAll();
    }

    @BeforeEach
    void setUp() {
        status.set(200);
        statusQueue.clear();
        retryAfterHeader.set(null);
        lastBody.set(null);
        lastAuth.set(null);
        when(promptProvider.systemPrompt()).thenReturn("system-prompt");
        when(promptProvider.userPrompt("")).thenReturn("user-prompt");
    }

    private OpenRouterProperties properties(String apiKey, String reasoningEffort, List<String> upstreamOnly,
                                            Boolean allowFallbacks, String pdfEngine) {
        return new OpenRouterProperties(apiKey, baseUrl, Duration.ofSeconds(5), Duration.ofSeconds(5), 16384,
                reasoningEffort, null, upstreamOnly, allowFallbacks, pdfEngine);
    }

    private OpenRouterOpenAIClient client(OpenRouterProperties properties, boolean captureContent, GenerationRetry retry) {
        return new OpenRouterOpenAIClient(OpenRouterTestRestClients.create(properties), properties, promptProvider,
                s3ContentReader, documentUrlSigner, tracer, LANGSMITH_METADATA, captureContent, LIMITS, retry);
    }

    private OpenRouterOpenAIClient client() {
        return client(properties("test-key", "low", null, null, null), false, NO_RETRY);
    }

    private OpenRouterOpenAIClient client(GenerationRetry retry) {
        return client(properties("test-key", "low", null, null, null), false, retry);
    }

    // OpenRouter Responses 응답(2026-11-09 실측 모양) — OpenAI 모양에 usage.cost 가 더 실리고 id 는 "gen-…"(generation 조회 키)이다.
    // 업스트림 이름(provider)은 Responses 응답에는 없고 GET /generation?id= 로만 나중에 조회된다
    private static String completed(String text, int in, int out, int reasoning) {
        return """
                {"id": "gen-1794201439-jNe0EyGVUfQGD5WHurmn", "status": "completed", "model": "openai/gpt-6-luna",
                 "error": null, "incomplete_details": null,
                 "output": [{"type": "reasoning", "id": "rs_1", "summary": []},
                            {"type": "message", "id": "msg_1", "role": "assistant",
                             "content": [{"type": "output_text", "text": %s, "annotations": []}]}],
                 "usage": {"input_tokens": %d, "output_tokens": %d, "total_tokens": %d,
                           "output_tokens_details": {"reasoning_tokens": %d}, "cost": 0.000123}}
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

    private JsonNode body() throws Exception {
        return JSON.readTree(lastBody.get());
    }

    private JsonNode userContent() throws Exception {
        return body().path("input").get(1).path("content");
    }

    private SpanData span() {
        List<SpanData> spans = spanExporter.getFinishedSpanItems();
        assertThat(spans).hasSize(1);
        return spans.get(0);
    }

    private static String str(SpanData span, String key) {
        return span.getAttributes().get(AttributeKey.stringKey(key));
    }

    private static Long lng(SpanData span, String key) {
        return span.getAttributes().get(AttributeKey.longKey(key));
    }

    @Nested
    class 요청_모양 {

        @Test
        void 접두사를_벗긴_OpenRouter_모델_ID와_strict_json_schema_를_보낸다() throws Exception {
            // given
            responseBody.set(completed(QUIZ_JSON, 85, 263, 170));

            // when
            List<QuizCommand> quizzes = client().generateQuizCommandsFromMarkdown(LUNA, "# 자료\n본문", "정확히 1문제");

            // then — "openrouter:openai/gpt-6-luna" → "openai/gpt-6-luna" (슬래시 포함 OpenRouter 원 ID 그대로)
            assertThat(quizzes).hasSize(1);
            assertThat(lastAuth.get()).isEqualTo("Bearer test-key");
            JsonNode body = body();
            assertThat(body.get("model").asText()).isEqualTo("openai/gpt-6-luna");
            assertThat(body.get("max_output_tokens").asInt()).isEqualTo(16384);
            assertThat(body.get("reasoning").get("effort").asText()).isEqualTo("low");
            assertThat(body.get("input").get(0).get("role").asText()).isEqualTo("system");
            assertThat(body.get("input").get(1).get("content").asText())
                    .startsWith("# 자료\n본문").contains("user-prompt").endsWith("정확히 1문제");
            JsonNode format = body.get("text").get("format");
            assertThat(format.get("type").asText()).isEqualTo("json_schema");
            assertThat(format.get("name").asText()).isEqualTo("quizzes");
            assertThat(format.get("strict").asBoolean()).isTrue();
        }

        @Test
        void 업스트림을_OpenAI_하나로_고정하고_폴백을_끈다() throws Exception {
            // given — 기본 설정. OpenRouter 표준 풀(OpenAI·Azure·Bedrock) 중 OpenAI 만 쓴다 — Bedrock 은 PDF 입력 미지원(2026-11-09 실호출)
            responseBody.set(completed("요약", 3, 4, 0));

            // when
            client().summarize(LUNA, "sys", "usr", 100);

            // then
            JsonNode provider = body().get("provider");
            assertThat(provider.get("only")).hasSize(1);
            assertThat(provider.get("only").get(0).asText()).isEqualTo("openai");
            assertThat(provider.get("allow_fallbacks").asBoolean(true)).isFalse();
        }

        @Test
        void 업스트림_목록을_비우면_provider_블록을_싣지_않는다() throws Exception {
            // given — OpenRouter 기본 라우팅에 맡기는 설정
            responseBody.set(completed("요약", 3, 4, 0));

            // when
            client(properties("test-key", "low", List.of(), null, null), false, NO_RETRY).summarize(LUNA, "sys", "usr", 100);

            // then
            assertThat(body().has("provider")).isFalse();
        }

        @Test
        void store_는_싣지_않는다() throws Exception {
            // given — OpenRouter Responses 는 store:true 를 400 으로 거절하고 false 는 문서에 없다. 상태 없는 API 라 키 자체를 뺀다
            responseBody.set(completed("요약", 3, 4, 0));

            // when
            client().summarize(LUNA, "sys", "usr", 100);

            // then
            assertThat(body().has("store")).isFalse();
        }

        @Test
        void reasoning_effort_를_비우면_요청에_싣지_않는다() throws Exception {
            // given
            responseBody.set(completed("요약", 3, 4, 0));

            // when
            client(properties("test-key", "", null, null, null), false, NO_RETRY).summarize(LUNA, "sys", "usr", 100);

            // then
            assertThat(body().has("reasoning")).isFalse();
        }

        @Test
        void 텍스트만_보내는_호출에는_PDF_파서_플러그인을_싣지_않는다() throws Exception {
            // given
            responseBody.set(completed("요약", 3, 4, 0));

            // when
            client().summarize(LUNA, "sys", "usr", 100);

            // then
            assertThat(body().has("plugins")).isFalse();
        }
    }

    @Nested
    class 문서_첨부 {

        @Test
        void 전사는_서명_URL_을_file_url_로_첨부하고_파서_엔진을_native_로_고정한다() throws Exception {
            // given — 엔진을 비우면 OpenRouter 가 네이티브 불가 시 mistral-ocr 로 조용히 바꾼다. 전사는 모델이 쪽을 직접 봐야 한다
            String signed = "https://bucket.s3.ap-northeast-2.amazonaws.com/member/m1/slices/doc%20a.pdf?X-Amz-Signature=abc";
            signedUrl.set(signed);
            responseBody.set(completed("{\"pages\":[{\"state\":\"SUCCESS\",\"content\":\"전사된 텍스트\"}]}", 55, 16, 0));

            // when
            String text = client().transcribeDocument(LUNA, SLICE_URL, "sys", "usr", 4096);

            // then
            assertThat(text).isEqualTo("<<<PAGE>>>\n전사된 텍스트");
            JsonNode body = body();
            JsonNode file = body.get("input").get(1).get("content").get(0);
            assertThat(file.get("type").asText()).isEqualTo("input_file");
            assertThat(file.get("file_url").asText()).isEqualTo(signed);
            assertThat(file.has("file_data")).isFalse();
            JsonNode plugin = body.get("plugins").get(0);
            assertThat(plugin.get("id").asText()).isEqualTo("file-parser");
            assertThat(plugin.at("/pdf/engine").asText()).isEqualTo("native");
            assertThat(body.at("/text/format/name").asText()).isEqualTo("transcription");
            assertThat(body.get("max_output_tokens").asInt()).isEqualTo(4096);
            verify(s3ContentReader, never()).download(anyString());
            SpanData span = span();
            assertThat(str(span, "langsmith.metadata.document_name")).isEqualTo("doc a.pdf");
            assertThat(str(span, "langsmith.metadata.document_delivery")).isEqualTo("url");
        }

        @Test
        void 서명_URL_이_꺼져_있으면_base64_file_data_로_첨부한다() throws Exception {
            // given
            when(s3ContentReader.download(SLICE_URL)).thenReturn(PDF);
            responseBody.set(completed("{\"pages\":[{\"state\":\"SUCCESS\",\"content\":\"전사된 텍스트\"}]}", 55, 16, 0));

            // when
            client().transcribeDocument(LUNA, SLICE_URL, "sys", "usr", 4096);

            // then
            JsonNode file = userContent().get(0);
            assertThat(file.get("filename").asText()).isEqualTo("doc a.pdf");
            assertThat(file.get("file_data").asText()).startsWith("data:application/pdf;base64,");
            assertThat(body().at("/plugins/0/pdf/engine").asText()).isEqualTo("native");
            assertThat(str(span(), "langsmith.metadata.document_delivery")).isEqualTo("base64");
            assertThat(lng(span(), "langsmith.metadata.document_size_bytes")).isEqualTo((long) PDF.length);
        }

        @Test
        void 파서_엔진을_비우면_plugins_를_싣지_않는다() throws Exception {
            // given
            when(s3ContentReader.download(SLICE_URL)).thenReturn(PDF);
            responseBody.set(completed("{\"pages\":[]}", 5, 1, 0));

            // when
            client(properties("test-key", "low", null, null, " "), false, NO_RETRY)
                    .transcribeDocument(LUNA, SLICE_URL, "sys", "usr", 100);

            // then
            assertThat(body().has("plugins")).isFalse();
        }

        @Test
        void 통째_생성은_pdf_를_input_file_로_첨부하고_지시문을_뒤에_싣는다() throws Exception {
            // given
            when(s3ContentReader.download("https://s3/member/m1/note.pdf")).thenReturn(PDF);
            responseBody.set(completed(QUIZ_JSON, 10, 5, 0));

            // when
            List<QuizCommand> quizzes = client().generateQuizCommands(LUNA,
                    QuizSourceDocument.withoutImages("https://s3/member/m1/note.pdf"), "");

            // then
            assertThat(quizzes).hasSize(1);
            JsonNode content = userContent();
            assertThat(content).hasSize(2);
            assertThat(content.get(0).path("type").asText()).isEqualTo("input_file");
            assertThat(content.get(0).path("filename").asText()).isEqualTo("note.pdf");
            assertThat(content.get(1).path("type").asText()).isEqualTo("input_text");
            assertThat(content.get(1).path("text").asText()).isEqualTo("user-prompt");
            assertThat(body().at("/plugins/0/pdf/engine").asText()).isEqualTo("native");
        }

        @Test
        void 노션_마크다운은_본문을_텍스트로_싣고_이미지는_input_image_로_붙인다() throws Exception {
            // given
            String md = "# 노트\n![도표](https://s3/img/a.png)\n본문";
            when(s3ContentReader.download("https://s3/member/m1/page.md")).thenReturn(md.getBytes(StandardCharsets.UTF_8));
            when(s3ContentReader.download("https://s3/img/a.png")).thenReturn(new byte[]{1, 2, 3});
            responseBody.set(completed(QUIZ_JSON, 10, 5, 0));
            QuizSourceDocument source = new QuizSourceDocument("https://s3/member/m1/page.md",
                    List.of(new QuizSourceImage("https://s3/img/a.png", ImageType.PNG, 3, 0, false)));

            // when
            client().generateQuizCommands(LUNA, source, "");

            // then — 이미지만 있는 호출에는 PDF 파서 플러그인이 붙지 않는다
            JsonNode content = userContent();
            assertThat(content).hasSize(3);
            assertThat(content.get(0).path("type").asText()).isEqualTo("input_text");
            assertThat(content.get(0).path("text").asText()).contains("![도표][이미지 1]");
            assertThat(content.get(1).path("type").asText()).isEqualTo("input_image");
            assertThat(content.get(1).path("image_url").asText()).startsWith("data:image/png;base64,");
            assertThat(body().has("plugins")).isFalse();
        }

        @Test
        void 빈_문서는_호출_없이_EmptyQuizSource_로_실패한다() {
            // given
            when(s3ContentReader.download("https://s3/member/m1/blank.md")).thenReturn("  \n ".getBytes(StandardCharsets.UTF_8));
            int before = requests.get();

            // when & then
            assertThatThrownBy(() -> client().generateQuizCommands(LUNA,
                    QuizSourceDocument.withoutImages("https://s3/member/m1/blank.md"), ""))
                    .isInstanceOf(EmptyQuizSourceException.class);
            assertThat(requests.get()).isEqualTo(before);
        }
    }

    @Nested
    class 응답_파싱과_스팬 {

        @Test
        void reasoning_항목을_건너뛰고_output_text_를_파싱하며_업스트림_고정값과_비용_generation_id_를_스팬에_남긴다() {
            // given
            responseBody.set(completed(QUIZ_JSON, 85, 263, 170));

            // when
            client().generateQuizCommandsFromMarkdown(LUNA, "본문", null);

            // then
            SpanData span = span();
            // 스팬 이름은 "<용도(응답 스키마 이름, 없으면 호출 종류)> <모델>" — 한 단계 안의 여러 호출(분류·개념 추출 등)이 관측 화면 트리에서 구분되게
            assertThat(span.getName()).isEqualTo("quizzes openai/gpt-6-luna");
            assertThat(str(span, "gen_ai.operation.name")).isEqualTo("chat");
            assertThat(str(span, "gen_ai.system")).isEqualTo("openrouter");
            assertThat(str(span, "gen_ai.request.model")).isEqualTo("openai/gpt-6-luna");
            assertThat(lng(span, "gen_ai.usage.input_tokens")).isEqualTo(85L);
            assertThat(lng(span, "gen_ai.usage.output_tokens")).isEqualTo(263L);
            assertThat(lng(span, "gen_ai.usage.total_tokens")).isEqualTo(348L);
            assertThat(str(span, "gen_ai.response.finish_reasons")).isEqualTo("completed");
            assertThat(lng(span, "langsmith.metadata.reasoning_tokens")).isEqualTo(170L);
            assertThat(str(span, "langsmith.metadata.ls_provider")).isEqualTo("openrouter");
            // 고정한 업스트림(설정)·응답 모델·비용·generation id — 실제 업스트림 이름은 Responses 응답에 없어 generation id 로 나중에 조회한다
            assertThat(str(span, "langsmith.metadata.upstream_pinned")).isEqualTo("openai");
            assertThat(str(span, "langsmith.metadata.upstream")).isNull();
            assertThat(str(span, "langsmith.metadata.upstream_model")).isEqualTo("openai/gpt-6-luna");
            assertThat(str(span, "langsmith.metadata.upstream_cost_usd")).isEqualTo("0.000123");
            assertThat(str(span, "langsmith.metadata.openrouter_generation_id")).isEqualTo("gen-1794201439-jNe0EyGVUfQGD5WHurmn");
            assertThat(lng(span, "langsmith.metadata.quiz_count")).isEqualTo(1L);
            assertThat(lng(span, "langsmith.metadata.openrouter_ms")).isNotNull();
        }

        @Test
        void 응답에_provider_가_있으면_upstream_으로_남기고_없는_항목은_태그하지_않는다() {
            // given — 폴백을 열어 응답에 업스트림 이름이 실리는 경우를 대비. 잘린 요약 픽스처에는 id·cost·model 이 없다
            responseBody.set("""
                    {"id": "gen-2", "status": "completed", "model": "openai/gpt-6-luna", "provider": "Azure",
                     "output": [{"type": "message", "content": [{"type": "output_text", "text": "요약"}]}],
                     "usage": {"input_tokens": 1, "output_tokens": 1, "total_tokens": 2}}
                    """);

            // when
            client().summarize(LUNA, "sys", "usr", 100);

            // then
            assertThat(str(span(), "langsmith.metadata.upstream")).isEqualTo("Azure");

            // given
            spanExporter.reset();
            responseBody.set(incomplete("- 줄1\n- 줄2\n- 잘린 꼬", "max_output_tokens"));

            // when
            String summary = client().summarize(LUNA, "sys", "usr", 500);

            // then — 상한에 잘린 요약은 마지막 완결 줄까지만(OpenAI 와 같다)
            assertThat(summary).isEqualTo("- 줄1\n- 줄2");
            SpanData span = span();
            assertThat(str(span, "gen_ai.response.finish_reasons")).isEqualTo("max_output_tokens");
            assertThat(str(span, "langsmith.metadata.upstream")).isNull();
            assertThat(str(span, "langsmith.metadata.upstream_cost_usd")).isNull();
            assertThat(str(span, "langsmith.metadata.openrouter_generation_id")).isNull();
            assertThat(str(span, "langsmith.metadata.upstream_pinned")).isEqualTo("openai");
        }

        @Test
        void 요약_텍스트가_없으면_EMPTY_SUMMARY_예외다() {
            // given
            responseBody.set("""
                    {"status": "completed", "output": [{"type": "reasoning", "summary": []}],
                     "usage": {"input_tokens": 1, "output_tokens": 1, "total_tokens": 2}}
                    """);

            // when & then
            assertThatThrownBy(() -> client().summarize(LUNA, "sys", "usr", 100))
                    .isInstanceOf(OpenRouterApiException.class)
                    .hasMessageContaining("EMPTY_SUMMARY");
            assertThat(span().getStatus().getStatusCode()).isEqualTo(StatusCode.ERROR);
        }

        @Test
        void 구조화_응답에_텍스트가_없으면_NoValidQuiz_예외고_잘린_JSON_은_파싱_예외다() {
            // given
            responseBody.set("""
                    {"status": "completed", "output": [], "usage": {"input_tokens": 1, "output_tokens": 0, "total_tokens": 1}}
                    """);

            // when & then
            assertThatThrownBy(() -> client().generateQuizCommandsFromMarkdown(LUNA, "본문", null))
                    .isInstanceOf(NoValidQuizException.class);
            responseBody.set(incomplete("{\"quizzes\": [{\"question\": \"q", "max_output_tokens"));
            assertThatThrownBy(() -> client().generateQuizCommandsFromMarkdown(LUNA, "본문", null))
                    .isInstanceOf(QuizJsonParseException.class)
                    .hasMessageContaining("max_output_tokens");
        }

        @Test
        void 폴더_제목과_개념_추출은_각_스키마_이름으로_요청한다() throws Exception {
            // given
            responseBody.set(completed("{\"title\": \"운영체제 스케줄링\"}", 10, 5, 0));

            // when
            String title = client().generateFolderTitle(LUNA, "title-system", "- 질문1");

            // then
            assertThat(title).isEqualTo("운영체제 스케줄링");
            assertThat(body().at("/text/format/name").asText()).isEqualTo("folder_title");
            assertThat(body().path("max_output_tokens").asInt()).isGreaterThanOrEqualTo(1024);

            // given
            responseBody.set(completed("{\"learningGoal\":\"목표\",\"concepts\":[\"A: a\"]}", 10, 20, 0));

            // when
            ConceptExtraction concepts = client().extractConcepts(LUNA, "sys", "usr");

            // then
            assertThat(concepts.learningGoal()).isEqualTo("목표");
            assertThat(body().at("/text/format/name").asText()).isEqualTo("concepts");
        }

        @Test
        void 구조화_호출은_넘긴_스키마와_상한으로_요청하고_응답_JSON_을_그대로_돌려준다() throws Exception {
            // given
            responseBody.set(completed("{\"groups\":[]}", 10, 20, 0));

            // when
            String json = client().completeStructured(LUNA, "sys", "usr", "concept_merge",
                    LlmSchemas.CONCEPT_MERGE_SCHEMA, 777);

            // then
            assertThat(json).isEqualTo("{\"groups\":[]}");
            assertThat(body().at("/text/format/name").asText()).isEqualTo("concept_merge");
            assertThat(body().get("max_output_tokens").asInt()).isEqualTo(777);
        }

        @Test
        void 구조화_호출의_스팬_이름은_스키마_이름과_모델이다() {
            // given — 단계들(route·concept·generate·filter)이 모두 completeStructured 를 쓰므로 스키마 이름이 용도를 가른다
            responseBody.set(completed("{\"groups\":[]}", 10, 20, 0));

            // when
            client().completeStructured(LUNA, "sys", "usr", "knowledge_type", LlmSchemas.CONCEPT_MERGE_SCHEMA, 777);

            // then
            assertThat(span().getName()).isEqualTo("knowledge_type openai/gpt-6-luna");
        }

        @Test
        void capture_content_가_켜지면_prompt_와_completion_을_스팬에_남긴다() {
            // given
            responseBody.set(completed("요약문", 3, 4, 0));

            // when
            client(properties("test-key", "low", null, null, null), true, NO_RETRY).summarize(LUNA, "sys", "usr", 100);

            // then
            SpanData span = span();
            assertThat(str(span, "gen_ai.prompt")).isEqualTo("sys\n\nusr");
            assertThat(str(span, "gen_ai.completion")).isEqualTo("요약문");
        }
    }

    @Nested
    class 오류_매핑 {

        @Test
        void HTTP_429_의_Retry_After_를_예외에_담고_스팬을_오류로_남긴다() {
            // given
            status.set(429);
            retryAfterHeader.set("7");
            responseBody.set("""
                    {"error": {"code": 429, "message": "Rate limit exceeded", "metadata": {"provider_name": "Amazon Bedrock"}}}
                    """);

            // when & then — OpenRouter 의 error.code 는 숫자(HTTP 상태)다. 메시지는 로그로만, 예외에는 코드·상태만
            assertThatThrownBy(() -> client().summarize(LUNA, "sys", "usr", 100))
                    .isInstanceOfSatisfying(OpenRouterApiException.class, e -> {
                        assertThat(e.statusCode()).isEqualTo(429);
                        assertThat(e.retryAfter()).contains(Duration.ofSeconds(7));
                    })
                    .hasMessageContaining("HTTP 429")
                    .hasMessageNotContaining("Rate limit exceeded");
            SpanData span = span();
            assertThat(span.getStatus().getStatusCode()).isEqualTo(StatusCode.ERROR);
            assertThat(str(span, "error.type")).isEqualTo("OpenRouterApiException");
            assertThat(lng(span, "langsmith.metadata.http_status")).isEqualTo(429L);
        }

        @Test
        void 크레딧_소진_402_와_가용_엔드포인트_없음_404_는_상태_코드를_그대로_싣는다() {
            // given
            status.set(402);
            responseBody.set("{\"error\": {\"code\": 402, \"message\": \"Insufficient credits\"}}");

            // when & then
            assertThatThrownBy(() -> client().summarize(LUNA, "sys", "usr", 100))
                    .isInstanceOfSatisfying(OpenRouterApiException.class, e -> assertThat(e.statusCode()).isEqualTo(402));

            // given — 고정한 업스트림(amazon-bedrock)에 가용 엔드포인트가 없을 때
            status.set(404);
            responseBody.set("{\"error\": {\"code\": 404, \"message\": \"No endpoints found that support the requested provider\"}}");

            // when & then
            assertThatThrownBy(() -> client().summarize(LUNA, "sys", "usr", 100))
                    .isInstanceOfSatisfying(OpenRouterApiException.class, e -> assertThat(e.statusCode()).isEqualTo(404));
        }

        @Test
        void 연결_실패는_상태_코드_없는_예외다() {
            // given — 닫힌 포트
            OpenRouterProperties unreachable = new OpenRouterProperties("test-key", "http://localhost:9/api/v1",
                    Duration.ofSeconds(2), Duration.ofSeconds(2), 16384, "low", null, null, null, null);

            // when & then
            assertThatThrownBy(() -> client(unreachable, false, NO_RETRY).summarize(LUNA, "sys", "usr", 100))
                    .isInstanceOfSatisfying(OpenRouterApiException.class, e -> assertThat(e.statusCode()).isEqualTo(-1));
        }

        @Test
        void API_키가_비어_있으면_호출_전에_설정_예외다() {
            // given
            int before = requests.get();

            // when & then
            assertThatThrownBy(() -> client(properties("", "low", null, null, null), false, NO_RETRY)
                    .summarize(LUNA, "sys", "usr", 100))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("OPENROUTER_API_KEY");
            assertThat(requests.get()).isEqualTo(before);
            assertThat(spanExporter.getFinishedSpanItems()).isEmpty();
        }

        @Test
        void 스로틀_429_후_성공하면_재시도_1회로_결과를_돌려주고_계측된다() {
            // given
            SimpleMeterRegistry registry = new SimpleMeterRegistry();
            statusQueue.add(429);
            responseBody.set(completed("요약 본문", 10, 5, 0));
            int before = requests.get();

            // when
            String result = client(new GenerationRetry(2, Duration.ZERO, registry)).summarize(LUNA, "sys", "usr", 100);

            // then
            assertThat(result).isEqualTo("요약 본문");
            assertThat(requests.get() - before).isEqualTo(2);
            assertThat(registry.counter("quiz.generation.retried", "operation", "summarize", "reason", "throttle").count())
                    .isEqualTo(1);
        }

        @Test
        void 크레딧_소진_402_는_재시도하지_않는다() {
            // given — 다시 불러도 같은 결과라 과금 위험만 있다
            SimpleMeterRegistry registry = new SimpleMeterRegistry();
            status.set(402);
            responseBody.set("{\"error\": {\"code\": 402, \"message\": \"Insufficient credits\"}}");
            int before = requests.get();

            // when & then
            assertThatThrownBy(() -> client(new GenerationRetry(2, Duration.ZERO, registry)).summarize(LUNA, "sys", "usr", 100))
                    .isInstanceOf(OpenRouterApiException.class);
            assertThat(requests.get() - before).isEqualTo(1);
        }
    }
}
