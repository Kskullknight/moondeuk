package kr.moondeuk.api.review.api;

import com.jayway.jsonpath.JsonPath;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpServer;
import kr.moondeuk.api.review.domain.QuizCommand;
import kr.moondeuk.api.review.infrastructure.S3.S3ContentWriter;
import kr.moondeuk.api.review.infrastructure.ai.LlmClient;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.core.task.SyncTaskExecutor;
import org.springframework.http.MediaType;
import org.springframework.scheduling.annotation.AsyncConfigurer;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.concurrent.Executor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

// 실 AWS 호출 금지 — LlmClient·S3ContentWriter는 페이크 빈으로 교체한다
@SpringBootTest(properties = "spring.main.allow-bean-definition-overriding=true")
@AutoConfigureMockMvc
@Import(ReviewApiIntegrationTest.ReviewTestConfig.class)
class ReviewApiIntegrationTest {

    static final String CLIENT_ID = "test-client-id.apps.googleusercontent.com";
    static final RSAKey GOOGLE_KEY = generateGoogleKey();
    static final HttpServer JWKS_SERVER = startJwksServer();
    static final FakeNotionServer NOTION = new FakeNotionServer();

    @DynamicPropertySource
    static void endpoints(DynamicPropertyRegistry registry) {
        registry.add("app.auth.google.jwk-set-uri",
                () -> "http://localhost:" + JWKS_SERVER.getAddress().getPort() + "/jwks");
        registry.add("app.connection.notion.base-url", NOTION::baseUrl);
    }

    @TestConfiguration
    static class ReviewTestConfig {

        @Bean
        public AsyncConfigurer syncAsyncConfigurer() {
            return new AsyncConfigurer() {
                @Override
                public Executor getAsyncExecutor() {
                    return new SyncTaskExecutor();
                }
            };
        }

        @Bean("sdkBedrockLlmClient")
        public LlmClient sdkBedrockLlmClient() {
            return new FakeLlmClient();
        }

        @Bean
        @Primary
        public S3ContentWriter fakeS3ContentWriter() {
            return (key, content, contentType) ->
                    "https://test-bucket.s3.us-east-1.amazonaws.com/" + key;
        }
    }

    static class FakeLlmClient implements LlmClient {

        List<QuizCommand> commands = List.of(new QuizCommand("DDD란?", "도메인 주도 설계"));
        boolean failNext;

        @Override
        public List<QuizCommand> generateQuizCommands(String documentUrl, String query) {
            if (failNext) {
                failNext = false;
                throw new RuntimeException("LLM 호출 실패");
            }
            return commands;
        }
    }

    @AfterAll
    static void tearDown() {
        JWKS_SERVER.stop(0);
        NOTION.stop();
    }

    @Autowired
    MockMvc mockMvc;

    @Autowired
    @Qualifier("sdkBedrockLlmClient")
    LlmClient llmClient;

    @BeforeEach
    void reset() {
        FakeLlmClient fake = (FakeLlmClient) llmClient;
        fake.commands = List.of(new QuizCommand("DDD란?", "도메인 주도 설계"));
        fake.failNext = false;
    }

    @Nested
    class 노션_퀴즈_생성 {

        @Test
        void 페이지마다_잡을_만들어_202를_반환하고_폴링하면_SUCCEEDED와_폴더_id를_준다() throws Exception {
            // given
            String accessToken = login("sub-review-ok");
            String connectionId = connect(accessToken);

            // when
            MvcResult result = mockMvc.perform(post("/api/reviews/notion")
                            .header("Authorization", "Bearer " + accessToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                    {"connectionId": "%s", "notionPageIds": ["root-1", "child-1"]}
                                    """.formatted(connectionId)))
                    .andExpect(status().isAccepted())
                    .andExpect(jsonPath("$.jobs.length()").value(2))
                    .andExpect(jsonPath("$.jobs[0].notionPageId").value("root-1"))
                    .andExpect(jsonPath("$.jobs[0].status").value("PENDING"))
                    .andExpect(jsonPath("$.jobs[1].status").value("PENDING"))
                    .andReturn();

            // then - 동기 실행이라 즉시 SUCCEEDED
            String jobId = JsonPath.read(result.getResponse().getContentAsString(), "$.jobs[0].jobId");
            mockMvc.perform(get("/api/reviews/jobs/" + jobId)
                            .header("Authorization", "Bearer " + accessToken))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.status").value("SUCCEEDED"))
                    .andExpect(jsonPath("$.progress").value(100))
                    .andExpect(jsonPath("$.folderId").isNotEmpty())
                    .andExpect(jsonPath("$.errorMessage").doesNotExist());
        }

        @Test
        void 생성_파이프라인이_실패하면_잡이_FAILED와_에러_메시지를_준다() throws Exception {
            // given
            String accessToken = login("sub-review-fail");
            String connectionId = connect(accessToken);
            ((FakeLlmClient) llmClient).failNext = true;

            // when
            MvcResult result = mockMvc.perform(post("/api/reviews/notion")
                            .header("Authorization", "Bearer " + accessToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                    {"connectionId": "%s", "notionPageIds": ["root-1"]}
                                    """.formatted(connectionId)))
                    .andExpect(status().isAccepted())
                    .andExpect(jsonPath("$.jobs[0].status").value("PENDING"))
                    .andReturn();

            // then
            String jobId = JsonPath.read(result.getResponse().getContentAsString(), "$.jobs[0].jobId");
            mockMvc.perform(get("/api/reviews/jobs/" + jobId)
                            .header("Authorization", "Bearer " + accessToken))
                    .andExpect(jsonPath("$.status").value("FAILED"))
                    .andExpect(jsonPath("$.errorMessage").isNotEmpty())
                    .andExpect(jsonPath("$.folderId").doesNotExist());
        }

        @Test
        void 페이지_목록이_비면_400을_반환한다() throws Exception {
            // given
            String accessToken = login("sub-review-empty");
            String connectionId = connect(accessToken);

            // when & then
            mockMvc.perform(post("/api/reviews/notion")
                            .header("Authorization", "Bearer " + accessToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                    {"connectionId": "%s", "notionPageIds": []}
                                    """.formatted(connectionId)))
                    .andExpect(status().isBadRequest());
        }

        @Test
        void 캐시에_없는_페이지가_섞이면_404를_반환하고_잡을_만들지_않는다() throws Exception {
            // given
            String accessToken = login("sub-review-ghost");
            String connectionId = connect(accessToken);

            // when & then
            mockMvc.perform(post("/api/reviews/notion")
                            .header("Authorization", "Bearer " + accessToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                    {"connectionId": "%s", "notionPageIds": ["root-1", "ghost"]}
                                    """.formatted(connectionId)))
                    .andExpect(status().isNotFound());
        }
    }

    @Nested
    class 잡_폴링 {

        @Test
        void 없는_잡이면_404를_반환한다() throws Exception {
            // given
            String accessToken = login("sub-review-nojob");

            // when & then
            mockMvc.perform(get("/api/reviews/jobs/unknown-job")
                            .header("Authorization", "Bearer " + accessToken))
                    .andExpect(status().isNotFound());
        }

        @Test
        void 타인의_잡이면_403을_반환한다() throws Exception {
            // given
            String ownerToken = login("sub-review-jobowner");
            String connectionId = connect(ownerToken);
            MvcResult result = mockMvc.perform(post("/api/reviews/notion")
                            .header("Authorization", "Bearer " + ownerToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                    {"connectionId": "%s", "notionPageIds": ["root-1"]}
                                    """.formatted(connectionId)))
                    .andExpect(status().isAccepted())
                    .andReturn();
            String jobId = JsonPath.read(result.getResponse().getContentAsString(), "$.jobs[0].jobId");
            String strangerToken = login("sub-review-jobstranger");

            // when & then
            mockMvc.perform(get("/api/reviews/jobs/" + jobId)
                            .header("Authorization", "Bearer " + strangerToken))
                    .andExpect(status().isForbidden());
        }
    }

    // --- 헬퍼 ---

    String login(String subject) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/auth/google")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"idToken\":\"" + googleIdToken(subject) + "\"}"))
                .andExpect(status().isOk())
                .andReturn();
        return JsonPath.read(result.getResponse().getContentAsString(), "$.accessToken");
    }

    String connect(String accessToken) throws Exception {
        MvcResult urlResult = mockMvc.perform(get("/api/connections/notion/authorize-url")
                        .header("Authorization", "Bearer " + accessToken))
                .andExpect(status().isOk())
                .andReturn();
        String url = JsonPath.read(urlResult.getResponse().getContentAsString(), "$.authorizeUrl");
        String state = url.substring(url.indexOf("state=") + "state=".length());

        MvcResult callback = mockMvc.perform(get("/api/connections/notion/callback")
                        .param("code", "auth-code-1")
                        .param("state", state))
                .andExpect(status().isFound())
                .andReturn();
        String location = callback.getResponse().getHeader("Location");
        assertThat(location).contains("status=success");
        return location.substring(location.indexOf("connectionId=") + "connectionId=".length());
    }

    static String googleIdToken(String subject) {
        try {
            Instant now = Instant.now();
            SignedJWT jwt = new SignedJWT(
                    new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(GOOGLE_KEY.getKeyID()).build(),
                    new JWTClaimsSet.Builder()
                            .issuer("https://accounts.google.com")
                            .audience(CLIENT_ID)
                            .subject(subject)
                            .claim("email", subject + "@example.com")
                            .claim("email_verified", true)
                            .issueTime(Date.from(now))
                            .expirationTime(Date.from(now.plusSeconds(3600)))
                            .build());
            jwt.sign(new RSASSASigner(GOOGLE_KEY));
            return jwt.serialize();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    static RSAKey generateGoogleKey() {
        try {
            return new RSAKeyGenerator(2048).keyID("google-kid").generate();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    static HttpServer startJwksServer() {
        try {
            byte[] jwks = new JWKSet(GOOGLE_KEY.toPublicJWK()).toString().getBytes(StandardCharsets.UTF_8);
            HttpServer server = HttpServer.create(new InetSocketAddress(0), 0);
            server.createContext("/jwks", exchange -> {
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, jwks.length);
                exchange.getResponseBody().write(jwks);
                exchange.close();
            });
            server.start();
            return server;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    // 항상 기본 응답을 주는 가짜 노션 (연동·수집·블록 추출용)
    static class FakeNotionServer {

        static final String TOKEN_RESPONSE = """
                {
                  "access_token": "notion-token-1",
                  "workspace_id": "ws-review-1",
                  "workspace_name": "리뷰 워크스페이스",
                  "bot_id": "bot-review-1"
                }
                """;
        static final String SEARCH_RESPONSE = """
                {
                  "results": [
                    {
                      "object": "page", "id": "root-1",
                      "parent": {"type": "workspace", "workspace": true},
                      "properties": {"Name": {"type": "title", "title": [{"plain_text": "공부 노트"}]}}
                    },
                    {
                      "object": "page", "id": "child-1",
                      "parent": {"type": "page_id", "page_id": "root-1"},
                      "properties": {"Name": {"type": "title", "title": [{"plain_text": "1주차"}]}}
                    }
                  ],
                  "has_more": false,
                  "next_cursor": null
                }
                """;
        static final String BLOCKS_RESPONSE = """
                {
                  "results": [
                    {
                      "id": "block-1", "type": "heading_1", "has_children": false,
                      "heading_1": {"rich_text": [{"plain_text": "정리"}]}
                    },
                    {
                      "id": "block-2", "type": "paragraph", "has_children": false,
                      "paragraph": {"rich_text": [{"plain_text": "본문 내용"}]}
                    }
                  ],
                  "has_more": false,
                  "next_cursor": null
                }
                """;

        private final HttpServer httpServer;

        FakeNotionServer() {
            try {
                httpServer = HttpServer.create(new InetSocketAddress(0), 0);
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
            httpServer.createContext("/", exchange -> {
                String path = exchange.getRequestURI().getPath();
                exchange.getRequestBody().readAllBytes();
                String body;
                int status = 200;
                if (path.equals("/v1/oauth/token")) {
                    body = TOKEN_RESPONSE;
                } else if (path.equals("/v1/search")) {
                    body = SEARCH_RESPONSE;
                } else if (path.startsWith("/v1/blocks/") && path.endsWith("/children")) {
                    body = BLOCKS_RESPONSE;
                } else {
                    status = 404;
                    body = "{\"code\":\"object_not_found\"}";
                }
                byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(status, bytes.length);
                exchange.getResponseBody().write(bytes);
                exchange.close();
            });
            httpServer.start();
        }

        String baseUrl() {
            return "http://localhost:" + httpServer.getAddress().getPort();
        }

        void stop() {
            httpServer.stop(0);
        }
    }
}
