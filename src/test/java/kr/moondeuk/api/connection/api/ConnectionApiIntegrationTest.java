package kr.moondeuk.api.connection.api;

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
import kr.moondeuk.api.connection.domain.repository.NotionPageRepository;
import kr.moondeuk.api.review.quiz.domain.QuizCommand;
import kr.moondeuk.api.review.quiz.domain.QuizFolder;
import kr.moondeuk.api.review.quiz.domain.QuizFolderSource;
import kr.moondeuk.api.review.quiz.domain.SourceType;
import kr.moondeuk.api.review.quiz.repository.QuizFolderRepository;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import kr.moondeuk.api.support.AbstractIntegrationTest;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.core.task.SyncTaskExecutor;
import org.springframework.scheduling.annotation.AsyncConfigurer;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Date;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
// @Nested 클래스는 감싸는 클래스의 @TestConfiguration 자동 감지를 상속하지 못해(7.0) 명시적으로 import한다
@Import(ConnectionApiIntegrationTest.SyncExecutorConfig.class)
class ConnectionApiIntegrationTest extends AbstractIntegrationTest {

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

    // 비동기 수집을 요청 스레드에서 실행해 테스트를 결정적으로 만든다
    // (applicationTaskExecutor 빈 교체만으로는 @Async에 적용되지 않아 AsyncConfigurer로 강제한다)
    @TestConfiguration
    static class SyncExecutorConfig {

        @Bean
        public AsyncConfigurer syncAsyncConfigurer() {
            return new AsyncConfigurer() {
                @Override
                public Executor getAsyncExecutor() {
                    return new SyncTaskExecutor();
                }
            };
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
    NotionPageRepository pageRepository;

    @Autowired
    QuizFolderRepository quizFolderRepository;

    @BeforeEach
    void resetNotion() {
        NOTION.reset();
    }

    @Nested
    class 인가_URL_발급 {

        @Test
        void 인증된_회원에게_노션_인가_URL을_발급한다() throws Exception {
            // given
            String accessToken = login("sub-conn-authurl");

            // when & then
            mockMvc.perform(get("/api/connections/notion/authorize-url")
                            .header("Authorization", "Bearer " + accessToken))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.authorizeUrl").value(
                            org.hamcrest.Matchers.containsString("state=")));
        }

        @Test
        void 토큰_없이_요청하면_401을_반환한다() throws Exception {
            // when & then
            mockMvc.perform(get("/api/connections/notion/authorize-url"))
                    .andExpect(status().isUnauthorized());
        }
    }

    @Nested
    class 콜백과_연동_수립 {

        @Test
        void 콜백이_성공하면_딥링크로_302하고_커넥션이_COMPLETED로_수립된다() throws Exception {
            // given
            String accessToken = login("sub-conn-callback");
            String state = issueState(accessToken);

            // when
            MvcResult callback = mockMvc.perform(
                            get("/api/connections/notion/callback")
                                    .param("code", "auth-code-1")
                                    .param("state", state))
                    .andExpect(status().isFound())
                    .andReturn();

            // then
            String location = callback.getResponse().getHeader("Location");
            assertThat(location).startsWith("moondeuk://connections/notion?status=success&connectionId=");
            String connectionId = location.substring(location.indexOf("connectionId=") + "connectionId=".length());

            mockMvc.perform(get("/api/connections")
                            .header("Authorization", "Bearer " + accessToken))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$[0].connectionId").value(connectionId))
                    .andExpect(jsonPath("$[0].workspaceId").value("ws-int-1"));

            mockMvc.perform(get("/api/content/sources/notion/items")
                            .param("connectionId", connectionId)
                            .header("Authorization", "Bearer " + accessToken))
                    .andExpect(jsonPath("$.status").value("COMPLETED"));
        }

        @Test
        void 사용자가_거부하면_denied_사유로_302한다() throws Exception {
            // when & then
            mockMvc.perform(get("/api/connections/notion/callback")
                            .param("error", "access_denied")
                            .param("state", "any"))
                    .andExpect(status().isFound())
                    .andExpect(result -> assertThat(result.getResponse().getHeader("Location"))
                            .isEqualTo("moondeuk://connections/notion?status=error&reason=denied"));
        }

        @Test
        void 모르는_state면_invalid_state_사유로_302한다() throws Exception {
            // when & then
            mockMvc.perform(get("/api/connections/notion/callback")
                            .param("code", "auth-code-1")
                            .param("state", "unknown-state"))
                    .andExpect(status().isFound())
                    .andExpect(result -> assertThat(result.getResponse().getHeader("Location"))
                            .isEqualTo("moondeuk://connections/notion?status=error&reason=invalid_state"));
        }

        @Test
        void 노션_토큰_교환이_실패하면_notion_error_사유로_302한다() throws Exception {
            // given
            String accessToken = login("sub-conn-notionerr");
            String state = issueState(accessToken);
            NOTION.enqueueError("/v1/oauth/token", 400, "{\"error\":\"invalid_grant\"}");

            // when & then
            mockMvc.perform(get("/api/connections/notion/callback")
                            .param("code", "bad-code")
                            .param("state", state))
                    .andExpect(status().isFound())
                    .andExpect(result -> assertThat(result.getResponse().getHeader("Location"))
                            .isEqualTo("moondeuk://connections/notion?status=error&reason=notion_error"));
        }
    }

    @Nested
    class 페이지_목록과_재동기화 {

        @Test
        void 캐시된_페이지를_2계층_트리로_반환한다() throws Exception {
            // given
            String accessToken = login("sub-conn-pages");
            String connectionId = connect(accessToken);

            // when & then - 손자(grandchild-1)는 빠지고 자식은 루트의 children으로 중첩된다
            mockMvc.perform(get("/api/content/sources/notion/items")
                            .param("connectionId", connectionId)
                            .header("Authorization", "Bearer " + accessToken))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.status").value("COMPLETED"))
                    .andExpect(jsonPath("$.lastSyncedAt").doesNotExist())
                    .andExpect(jsonPath("$.items.length()").value(1))
                    .andExpect(jsonPath("$.items[0].id").value("root-1"))
                    .andExpect(jsonPath("$.items[0].title").value("루트 페이지"))
                    .andExpect(jsonPath("$.items[0].parentId").doesNotExist())
                    .andExpect(jsonPath("$.items[0].objectType").doesNotExist())
                    .andExpect(jsonPath("$.items[0].children.length()").value(1))
                    .andExpect(jsonPath("$.items[0].children[0].id").value("child-1"))
                    .andExpect(jsonPath("$.items[0].children[0].title").value("자식 페이지"));
        }

        @Test
        void 수동_재동기화는_202를_반환하고_다시_COMPLETED가_된다() throws Exception {
            // given
            String accessToken = login("sub-conn-resync");
            String connectionId = connect(accessToken);

            // when
            mockMvc.perform(post("/api/connections/" + connectionId + "/sync")
                            .header("Authorization", "Bearer " + accessToken))
                    .andExpect(status().isAccepted());

            // then
            mockMvc.perform(get("/api/content/sources/notion/items")
                            .param("connectionId", connectionId)
                            .header("Authorization", "Bearer " + accessToken))
                    .andExpect(jsonPath("$.status").value("COMPLETED"));
        }

        @Test
        void 없는_커넥션이면_404를_반환한다() throws Exception {
            // given
            String accessToken = login("sub-conn-404");

            // when & then
            mockMvc.perform(get("/api/content/sources/notion/items")
                            .param("connectionId", "unknown-id")
                            .header("Authorization", "Bearer " + accessToken))
                    .andExpect(status().isNotFound());
        }

        @Test
        void 타인의_커넥션이면_403을_반환한다() throws Exception {
            // given
            String ownerToken = login("sub-conn-owner");
            String connectionId = connect(ownerToken);
            String strangerToken = login("sub-conn-stranger");

            // when & then
            mockMvc.perform(get("/api/content/sources/notion/items")
                            .param("connectionId", connectionId)
                            .header("Authorization", "Bearer " + strangerToken))
                    .andExpect(status().isForbidden());
        }

        @Test
        void connectionId_없이_조회하면_단일_연결을_사용한다() throws Exception {
            // given
            String accessToken = login("sub-conn-sole");
            connect(accessToken);

            // when & then
            mockMvc.perform(get("/api/content/sources/notion/items")
                            .header("Authorization", "Bearer " + accessToken))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.status").value("COMPLETED"));
        }

        @Test
        void connectionId_없이_조회할_때_연결이_없으면_409를_반환한다() throws Exception {
            // given
            String accessToken = login("sub-conn-none");

            // when & then
            mockMvc.perform(get("/api/content/sources/notion/items")
                            .header("Authorization", "Bearer " + accessToken))
                    .andExpect(status().isConflict());
        }

        @Test
        void connectionId_없이_조회할_때_연결이_여러_개면_400을_반환한다() throws Exception {
            // given - 커넥션 유일성이 (member, workspace)라 워크스페이스가 달라야 둘이 된다
            String accessToken = login("sub-conn-multi");
            connect(accessToken);
            NOTION.enqueueError("/v1/oauth/token", 200, """
                    {
                      "access_token": "notion-token-2",
                      "workspace_id": "ws-int-2",
                      "workspace_name": "두 번째 워크스페이스",
                      "bot_id": "bot-int-2"
                    }
                    """);
            connect(accessToken);

            // when & then
            mockMvc.perform(get("/api/content/sources/notion/items")
                            .header("Authorization", "Bearer " + accessToken))
                    .andExpect(status().isBadRequest());
        }
    }

    @Nested
    class 실시간_검색 {

        @Test
        void 검색어로_노션을_실시간_프록시한다() throws Exception {
            // given
            String accessToken = login("sub-conn-search");
            String connectionId = connect(accessToken);

            // when & then - 검색은 평탄 목록이라 손자까지 3건 그대로 온다. 원소는 id·title·icon만 노출한다
            mockMvc.perform(get("/api/connections/" + connectionId + "/pages/search")
                            .param("query", "루트")
                            .header("Authorization", "Bearer " + accessToken))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.pages.length()").value(3))
                    .andExpect(jsonPath("$.pages[0].id").value("root-1"))
                    .andExpect(jsonPath("$.pages[0].title").value("루트 페이지"))
                    .andExpect(jsonPath("$.pages[0].icon").value("📄"))
                    .andExpect(jsonPath("$.pages[1].icon").value(org.hamcrest.Matchers.nullValue()))
                    .andExpect(jsonPath("$.pages[0].parentId").doesNotExist())
                    .andExpect(jsonPath("$.pages[0].objectType").doesNotExist());
        }

        @Test
        void 빈_검색어면_400을_반환한다() throws Exception {
            // given
            String accessToken = login("sub-conn-emptyq");
            String connectionId = connect(accessToken);

            // when & then
            mockMvc.perform(get("/api/connections/" + connectionId + "/pages/search")
                            .param("query", " ")
                            .header("Authorization", "Bearer " + accessToken))
                    .andExpect(status().isBadRequest());
        }

        @Test
        void 검색_중_노션이_401이면_409를_반환하고_커넥션이_REVOKED가_된다() throws Exception {
            // given
            String accessToken = login("sub-conn-revoke");
            String connectionId = connect(accessToken);
            NOTION.enqueueError("/v1/search", 401, "{\"code\":\"unauthorized\"}");

            // when
            mockMvc.perform(get("/api/connections/" + connectionId + "/pages/search")
                            .param("query", "루트")
                            .header("Authorization", "Bearer " + accessToken))
                    .andExpect(status().isConflict());

            // then - REVOKED가 커밋됐다면 두 번째 검색은 노션에 나가기 전에 409로 끊긴다
            mockMvc.perform(get("/api/connections/" + connectionId + "/pages/search")
                            .param("query", "루트")
                            .header("Authorization", "Bearer " + accessToken))
                    .andExpect(status().isConflict());
        }
    }

    @Nested
    class 연동_해제 {

        @Test
        void 해제하면_204를_반환하고_커넥션과_페이지_캐시가_사라진다() throws Exception {
            // given — COMPLETED 커넥션 + 캐시 페이지
            String accessToken = login("sub-conn-disconnect");
            String connectionId = connect(accessToken);
            assertThat(pageRepository.findAllByConnectionId(connectionId)).isNotEmpty();

            // when
            mockMvc.perform(delete("/api/connections/" + connectionId)
                            .header("Authorization", "Bearer " + accessToken))
                    .andExpect(status().isNoContent());

            // then — 페이지 캐시 비고, 목록에서 사라짐
            assertThat(pageRepository.findAllByConnectionId(connectionId)).isEmpty();
            mockMvc.perform(get("/api/connections")
                            .header("Authorization", "Bearer " + accessToken))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.length()").value(0));
        }

        @Test
        void 없는_커넥션이면_404를_반환한다() throws Exception {
            // given
            String accessToken = login("sub-conn-del-404");

            // when & then
            mockMvc.perform(delete("/api/connections/unknown-id")
                            .header("Authorization", "Bearer " + accessToken))
                    .andExpect(status().isNotFound());
        }

        @Test
        void 남의_커넥션이면_404로_위장한다() throws Exception {
            // given — 소유자가 만든 커넥션, 타인이 삭제 시도
            String ownerToken = login("sub-conn-del-owner");
            String connectionId = connect(ownerToken);
            String strangerToken = login("sub-conn-del-stranger");

            // when & then — 403 아님, 404 위장
            mockMvc.perform(delete("/api/connections/" + connectionId)
                            .header("Authorization", "Bearer " + strangerToken))
                    .andExpect(status().isNotFound());

            // 소유자 것은 그대로 살아 있음
            mockMvc.perform(get("/api/connections")
                            .header("Authorization", "Bearer " + ownerToken))
                    .andExpect(jsonPath("$.length()").value(1));
        }

        @Test
        void 해제_후_같은_워크스페이스를_재연동하면_새_커넥션이_수립된다() throws Exception {
            // given — 연동 후 해제
            String accessToken = login("sub-conn-reconnect");
            String firstId = connect(accessToken);
            mockMvc.perform(delete("/api/connections/" + firstId)
                            .header("Authorization", "Bearer " + accessToken))
                    .andExpect(status().isNoContent());

            // when — 같은 회원이 재연동
            String secondId = connect(accessToken);

            // then — 새 커넥션 1개, unique(member_id, workspace_id) 충돌 없음
            assertThat(secondId).isNotEqualTo(firstId);
            mockMvc.perform(get("/api/connections")
                            .header("Authorization", "Bearer " + accessToken))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.length()").value(1));
        }

        @Test
        void 해제해도_그_연동으로_만든_퀴즈_폴더는_유지된다() throws Exception {
            // given — 커넥션 + 그 회원의 노션 소스 퀴즈 폴더
            String accessToken = login("sub-conn-keep-folder");
            String memberId = subjectOf(accessToken);
            String connectionId = connect(accessToken);
            QuizFolder folder = QuizFolder.create(memberId, "노션 정리",
                    List.of(new QuizFolderSource("notion-file-1", SourceType.NOTION)),
                    List.of(new QuizCommand("q", "a"))).folder();
            quizFolderRepository.save(folder);

            // when
            mockMvc.perform(delete("/api/connections/" + connectionId)
                            .header("Authorization", "Bearer " + accessToken))
                    .andExpect(status().isNoContent());

            // then — 폴더는 API 경유로도 그대로 조회된다 (OSIV 환경에서 실제 동작 검증)
            mockMvc.perform(get("/api/quiz-folders")
                            .header("Authorization", "Bearer " + accessToken))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.folders.length()").value(1))
                    .andExpect(jsonPath("$.folders[0].folderId").value(folder.getId()))
                    .andExpect(jsonPath("$.folders[0].name").value("노션 정리"));
        }
    }

    // --- 헬퍼 ---

    static String subjectOf(String accessToken) {
        try {
            return SignedJWT.parse(accessToken).getJWTClaimsSet().getSubject();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    String login(String subject) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/auth/google")
                        .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                        .content("{\"idToken\":\"" + googleIdToken(subject) + "\"}"))
                .andExpect(status().isOk())
                .andReturn();
        return JsonPath.read(result.getResponse().getContentAsString(), "$.accessToken");
    }

    String issueState(String accessToken) throws Exception {
        MvcResult result = mockMvc.perform(get("/api/connections/notion/authorize-url")
                        .header("Authorization", "Bearer " + accessToken))
                .andExpect(status().isOk())
                .andReturn();
        String url = JsonPath.read(result.getResponse().getContentAsString(), "$.authorizeUrl");
        return url.substring(url.indexOf("state=") + "state=".length());
    }

    String connect(String accessToken) throws Exception {
        String state = issueState(accessToken);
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

    // 큐에 넣은 응답을 우선 소비하고, 없으면 경로별 기본 응답을 준다
    static class FakeNotionServer {

        static final String DEFAULT_TOKEN_RESPONSE = """
                {
                  "access_token": "notion-token-1",
                  "workspace_id": "ws-int-1",
                  "workspace_name": "통합 워크스페이스",
                  "bot_id": "bot-int-1"
                }
                """;
        static final String DEFAULT_SEARCH_RESPONSE = """
                {
                  "results": [
                    {
                      "object": "page", "id": "root-1",
                      "icon": {"type": "emoji", "emoji": "📄"},
                      "parent": {"type": "workspace", "workspace": true},
                      "properties": {"Name": {"type": "title", "title": [{"plain_text": "루트 페이지"}]}}
                    },
                    {
                      "object": "page", "id": "child-1",
                      "parent": {"type": "page_id", "page_id": "root-1"},
                      "properties": {"Name": {"type": "title", "title": [{"plain_text": "자식 페이지"}]}}
                    },
                    {
                      "object": "page", "id": "grandchild-1",
                      "parent": {"type": "page_id", "page_id": "child-1"},
                      "properties": {"Name": {"type": "title", "title": [{"plain_text": "손자 페이지"}]}}
                    }
                  ],
                  "has_more": false,
                  "next_cursor": null
                }
                """;
        static final String DEFAULT_BLOCKS_RESPONSE = """
                {
                  "results": [
                    {
                      "id": "block-1", "type": "paragraph", "has_children": false,
                      "paragraph": {"rich_text": [{"plain_text": "통합 테스트 본문"}]}
                    }
                  ],
                  "has_more": false,
                  "next_cursor": null
                }
                """;

        private final HttpServer httpServer;
        private final Map<String, Deque<Response>> queued = new HashMap<>();

        record Response(int status, String body) {
        }

        FakeNotionServer() {
            try {
                httpServer = HttpServer.create(new InetSocketAddress(0), 0);
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
            httpServer.createContext("/", exchange -> {
                String path = exchange.getRequestURI().getPath();
                exchange.getRequestBody().readAllBytes();
                Response response = respond(path);
                byte[] bytes = response.body().getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(response.status(), bytes.length);
                exchange.getResponseBody().write(bytes);
                exchange.close();
            });
            httpServer.start();
        }

        private synchronized Response respond(String path) {
            Deque<Response> queue = queued.get(path);
            if (queue != null && !queue.isEmpty()) {
                return queue.poll();
            }
            if (path.equals("/v1/oauth/token")) {
                return new Response(200, DEFAULT_TOKEN_RESPONSE);
            }
            if (path.equals("/v1/search")) {
                return new Response(200, DEFAULT_SEARCH_RESPONSE);
            }
            if (path.startsWith("/v1/blocks/") && path.endsWith("/children")) {
                return new Response(200, DEFAULT_BLOCKS_RESPONSE);
            }
            return new Response(404, "{\"code\":\"object_not_found\"}");
        }

        synchronized void enqueueError(String path, int status, String body) {
            queued.computeIfAbsent(path, k -> new ArrayDeque<>()).add(new Response(status, body));
        }

        synchronized void reset() {
            queued.clear();
        }

        String baseUrl() {
            return "http://localhost:" + httpServer.getAddress().getPort();
        }

        void stop() {
            httpServer.stop(0);
        }
    }
}
