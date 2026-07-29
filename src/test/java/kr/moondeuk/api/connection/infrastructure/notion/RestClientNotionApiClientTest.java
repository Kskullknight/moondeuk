package kr.moondeuk.api.connection.infrastructure.notion;

import com.sun.net.httpserver.HttpServer;
import kr.moondeuk.api.connection.domain.NotionTreePolicy;
import kr.moondeuk.api.connection.exception.NotionApiException;
import kr.moondeuk.api.connection.exception.NotionUnauthorizedException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClient;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RestClientNotionApiClientTest {

    FakeNotionServer server;
    RestClientNotionApiClient client;

    @BeforeEach
    void setUp() throws IOException {
        server = new FakeNotionServer();
        NotionProperties properties = new NotionProperties(
                "client-id", "client-secret", "https://api.moondeuk.kr/api/connections/notion/callback",
                null, server.baseUrl(), null, Duration.ofMinutes(10), "test-secret-key-32bytes-minimum!!");
        RestClient restClient = RestClient.builder()
                .baseUrl(properties.baseUrl())
                .defaultHeader("Notion-Version", properties.apiVersion())
                .build();
        client = new RestClientNotionApiClient(restClient, properties, new NotionTreePolicy());
    }

    @AfterEach
    void tearDown() {
        server.stop();
    }

    @Nested
    class 코드_교환 {

        @Test
        void 코드를_교환하면_토큰과_워크스페이스_정보를_받는다() {
            // given
            server.enqueue("/v1/oauth/token", """
                    {
                      "access_token": "secret-token",
                      "workspace_id": "ws-1",
                      "workspace_name": "준수의 워크스페이스",
                      "bot_id": "bot-1"
                    }
                    """);

            // when
            NotionWorkspaceInfo info = client.exchangeCode("auth-code-1");

            // then
            assertThat(info.accessToken()).isEqualTo("secret-token");
            assertThat(info.workspaceId()).isEqualTo("ws-1");
            assertThat(info.workspaceName()).isEqualTo("준수의 워크스페이스");
            assertThat(info.botId()).isEqualTo("bot-1");

            RecordedRequest request = server.lastRequest("/v1/oauth/token");
            String expectedBasic = "Basic " + Base64.getEncoder()
                    .encodeToString("client-id:client-secret".getBytes(StandardCharsets.UTF_8));
            assertThat(request.authorization()).isEqualTo(expectedBasic);
            assertThat(request.body()).contains("\"grant_type\":\"authorization_code\"");
            assertThat(request.body()).contains("\"code\":\"auth-code-1\"");
        }

        @Test
        void 교환이_실패하면_NotionApiException을_던진다() {
            // given
            server.enqueueError("/v1/oauth/token", 400, "{\"error\":\"invalid_grant\"}");

            // when & then
            assertThatThrownBy(() -> client.exchangeCode("bad-code"))
                    .isInstanceOf(NotionApiException.class);
        }
    }

    @Nested
    class 전체_페이지_수집 {

        @Test
        void 커서_페이지네이션을_따라가며_전부_수집하고_parent를_매핑한다() {
            // given - 1페이지: 루트 페이지 + 자식 페이지, 2페이지: data_source 행 페이지 + data_source
            server.enqueue("/v1/search", """
                    {
                      "results": [
                        {
                          "object": "page", "id": "root-page",
                          "icon": {"type": "emoji", "emoji": "📔"},
                          "parent": {"type": "workspace", "workspace": true},
                          "properties": {"Name": {"type": "title", "title": [{"plain_text": "공부 노트"}]}}
                        },
                        {
                          "object": "page", "id": "child-page",
                          "icon": {"type": "external", "external": {"url": "https://img.example/i.png"}},
                          "parent": {"type": "page_id", "page_id": "root-page"},
                          "properties": {"제목": {"type": "title", "title": [{"plain_text": "1주차"}]}}
                        }
                      ],
                      "has_more": true,
                      "next_cursor": "cursor-1"
                    }
                    """);
            server.enqueue("/v1/search", """
                    {
                      "results": [
                        {
                          "object": "page", "id": "row-page",
                          "parent": {"type": "data_source_id", "data_source_id": "ds-1", "database_id": "db-1"},
                          "properties": {"이름": {"type": "title", "title": [{"plain_text": "행 페이지"}]}}
                        },
                        {
                          "object": "data_source", "id": "ds-1",
                          "parent": {"type": "database_id", "database_id": "db-1"},
                          "database_parent": {"type": "page_id", "page_id": "root-page"},
                          "title": [{"plain_text": "정리 표"}]
                        }
                      ],
                      "has_more": false,
                      "next_cursor": null
                    }
                    """);

            // when
            List<NotionPageNode> nodes = client.searchAllPages("token-1");

            // then - emoji icon만 문자열로 오고, external icon이나 icon 없음은 null이다
            assertThat(nodes).containsExactlyInAnyOrder(
                    new NotionPageNode("root-page", null, "공부 노트", "📔"),
                    new NotionPageNode("child-page", "root-page", "1주차", null),
                    new NotionPageNode("row-page", "db-1", "행 페이지", null),
                    new NotionPageNode("db-1", "root-page", "정리 표", null));

            assertThat(server.lastRequest("/v1/search").body()).contains("\"start_cursor\":\"cursor-1\"");
            assertThat(server.lastRequest("/v1/search").authorization()).isEqualTo("Bearer token-1");
        }

        @Test
        void 같은_database의_data_source가_여러_개면_하나의_DATABASE_노드로_합친다() {
            // given
            server.enqueue("/v1/search", """
                    {
                      "results": [
                        {
                          "object": "data_source", "id": "ds-1",
                          "parent": {"type": "database_id", "database_id": "db-1"},
                          "database_parent": {"type": "workspace", "workspace": true},
                          "title": [{"plain_text": "소스 A"}]
                        },
                        {
                          "object": "data_source", "id": "ds-2",
                          "parent": {"type": "database_id", "database_id": "db-1"},
                          "database_parent": {"type": "workspace", "workspace": true},
                          "title": [{"plain_text": "소스 B"}]
                        }
                      ],
                      "has_more": false,
                      "next_cursor": null
                    }
                    """);

            // when
            List<NotionPageNode> nodes = client.searchAllPages("token-1");

            // then - database_parent 로 판정하므로 추가 조회가 없다
            assertThat(nodes).hasSize(1);
            assertThat(nodes.get(0).notionPageId()).isEqualTo("db-1");
            assertThat(nodes.get(0).parentId()).isNull();
            assertThat(server.requestCount("/v1/databases/db-1")).isZero();
        }

        @Test
        void block에_중첩된_페이지는_수집에서_제외한다() {
            // given - 토글·컬럼 안에 만든 페이지는 parent가 block_id로 온다
            server.enqueue("/v1/search", """
                    {
                      "results": [
                        {
                          "object": "page", "id": "root-page",
                          "parent": {"type": "workspace", "workspace": true},
                          "properties": {"Name": {"type": "title", "title": [{"plain_text": "공부 노트"}]}}
                        },
                        {
                          "object": "page", "id": "block-nested",
                          "parent": {"type": "block_id", "block_id": "blk-1"},
                          "properties": {"Name": {"type": "title", "title": [{"plain_text": "토글 속 페이지"}]}}
                        }
                      ],
                      "has_more": false,
                      "next_cursor": null
                    }
                    """);

            // when
            List<NotionPageNode> nodes = client.searchAllPages("token-1");

            // then
            assertThat(nodes).containsExactly(new NotionPageNode("root-page", null, "공부 노트", null));
        }



        @Test
        void block에_중첩된_database는_노드를_만들지_않는다() {
            // given - 소속 database의 parent가 block이면 트리에 올릴 자리가 없다
            server.enqueue("/v1/search", """
                    {
                      "results": [
                        {
                          "object": "data_source", "id": "ds-1",
                          "parent": {"type": "database_id", "database_id": "db-1"},
                          "database_parent": {"type": "block_id", "block_id": "blk-1"},
                          "title": [{"plain_text": "소스 A"}]
                        },
                        {
                          "object": "data_source", "id": "ds-2",
                          "parent": {"type": "database_id", "database_id": "db-1"},
                          "database_parent": {"type": "block_id", "block_id": "blk-1"},
                          "title": [{"plain_text": "소스 B"}]
                        }
                      ],
                      "has_more": false,
                      "next_cursor": null
                    }
                    """);

            // when
            List<NotionPageNode> nodes = client.searchAllPages("token-1");

            // then - 판정에 추가 조회가 필요 없다
            assertThat(nodes).isEmpty();
            assertThat(server.requestCount("/v1/databases/db-1")).isZero();
        }

        @Test
        void 휴지통이거나_보관된_페이지는_수집에서_제외한다() {
            // given
            server.enqueue("/v1/search", """
                    {
                      "results": [
                        {
                          "object": "page", "id": "root-page",
                          "parent": {"type": "workspace", "workspace": true},
                          "properties": {"Name": {"type": "title", "title": [{"plain_text": "공부 노트"}]}}
                        },
                        {
                          "object": "page", "id": "trashed-page", "in_trash": true,
                          "parent": {"type": "workspace", "workspace": true},
                          "properties": {"Name": {"type": "title", "title": [{"plain_text": "버린 페이지"}]}}
                        },
                        {
                          "object": "page", "id": "archived-page", "is_archived": true,
                          "parent": {"type": "workspace", "workspace": true},
                          "properties": {"Name": {"type": "title", "title": [{"plain_text": "보관한 페이지"}]}}
                        }
                      ],
                      "has_more": false,
                      "next_cursor": null
                    }
                    """);

            // when
            List<NotionPageNode> nodes = client.searchAllPages("token-1");

            // then
            assertThat(nodes).containsExactly(new NotionPageNode("root-page", null, "공부 노트", null));
        }

        @Test
        void 휴지통_data_source는_건너뛰고_같은_database의_정상_data_source로_노드를_만든다() {
            // given - 휴지통 data_source가 dedupe 자리를 선점해 database 노드를 없애면 안 된다
            server.enqueue("/v1/search", """
                    {
                      "results": [
                        {
                          "object": "data_source", "id": "ds-1", "in_trash": true,
                          "parent": {"type": "database_id", "database_id": "db-1"},
                          "database_parent": {"type": "workspace", "workspace": true},
                          "title": [{"plain_text": "버린 소스"}]
                        },
                        {
                          "object": "data_source", "id": "ds-2",
                          "parent": {"type": "database_id", "database_id": "db-1"},
                          "database_parent": {"type": "workspace", "workspace": true},
                          "title": [{"plain_text": "정리 표"}]
                        }
                      ],
                      "has_more": false,
                      "next_cursor": null
                    }
                    """);

            // when
            List<NotionPageNode> nodes = client.searchAllPages("token-1");

            // then
            assertThat(nodes).containsExactly(new NotionPageNode("db-1", null, "정리 표", null));
        }

        @Test
        void 노션이_401을_반환하면_NotionUnauthorizedException을_던진다() {
            // given
            server.enqueueError("/v1/search", 401, "{\"code\":\"unauthorized\"}");

            // when & then
            assertThatThrownBy(() -> client.searchAllPages("revoked-token"))
                    .isInstanceOf(NotionUnauthorizedException.class);
        }

        @Test
        void 노션이_5xx를_반환하면_NotionApiException을_던진다() {
            // given
            server.enqueueError("/v1/search", 500, "{\"code\":\"internal_server_error\"}");

            // when & then
            assertThatThrownBy(() -> client.searchAllPages("token-1"))
                    .isInstanceOf(NotionApiException.class);
        }
    }

    @Nested
    class 검색_프록시 {

        @Test
        void query를_전달하고_첫_페이지만_반환한다() {
            // given
            server.enqueue("/v1/search", """
                    {
                      "results": [
                        {
                          "object": "page", "id": "found-page",
                          "icon": {"type": "emoji", "emoji": "📌"},
                          "parent": {"type": "page_id", "page_id": "root-page"},
                          "properties": {"Name": {"type": "title", "title": [{"plain_text": "3주차 정리"}]}}
                        }
                      ],
                      "has_more": true,
                      "next_cursor": "cursor-x"
                    }
                    """);

            // when
            List<NotionPageNode> nodes = client.searchPagesByQuery("token-1", "3주차");

            // then - has_more=true여도 추가 요청 없음
            assertThat(nodes).containsExactly(
                    new NotionPageNode("found-page", "root-page", "3주차 정리", "📌"));
            assertThat(server.requestCount("/v1/search")).isEqualTo(1);
            assertThat(server.lastRequest("/v1/search").body()).contains("\"query\":\"3주차\"");
        }

        @Test
        void 검색_결과에서도_block에_중첩된_페이지와_휴지통_페이지를_제외한다() {
            // given - 온보딩 단일 선택과 복수 선택 경로에 같은 기준이 적용되어야 한다
            server.enqueue("/v1/search", """
                    {
                      "results": [
                        {
                          "object": "page", "id": "found-page",
                          "parent": {"type": "page_id", "page_id": "root-page"},
                          "properties": {"Name": {"type": "title", "title": [{"plain_text": "3주차 정리"}]}}
                        },
                        {
                          "object": "page", "id": "block-nested",
                          "parent": {"type": "block_id", "block_id": "blk-1"},
                          "properties": {"Name": {"type": "title", "title": [{"plain_text": "3주차 토글"}]}}
                        },
                        {
                          "object": "page", "id": "trashed-page", "in_trash": true,
                          "parent": {"type": "page_id", "page_id": "root-page"},
                          "properties": {"Name": {"type": "title", "title": [{"plain_text": "3주차 초안"}]}}
                        }
                      ],
                      "has_more": false,
                      "next_cursor": null
                    }
                    """);

            // when
            List<NotionPageNode> nodes = client.searchPagesByQuery("token-1", "3주차");

            // then
            assertThat(nodes).containsExactly(
                    new NotionPageNode("found-page", "root-page", "3주차 정리", null));
        }
    }

    @Nested
    class 페이지_마크다운_추출 {

        @Test
        void 자식_블록을_재귀로_따라가되_child_page는_하강하지_않는다() {
            // given
            server.enqueue("/v1/blocks/page-1/children", """
                    {
                      "results": [
                        {
                          "id": "b1", "type": "heading_1", "has_children": false,
                          "heading_1": {"rich_text": [{"plain_text": "제목"}]}
                        },
                        {
                          "id": "b2", "type": "toggle", "has_children": true,
                          "toggle": {"rich_text": [{"plain_text": "토글"}]}
                        },
                        {
                          "id": "b3", "type": "child_page", "has_children": true,
                          "child_page": {"title": "자식 페이지"}
                        }
                      ],
                      "has_more": false,
                      "next_cursor": null
                    }
                    """);
            server.enqueue("/v1/blocks/b2/children", """
                    {
                      "results": [
                        {
                          "id": "b2-1", "type": "paragraph", "has_children": false,
                          "paragraph": {"rich_text": [{"plain_text": "토글 안 내용"}]}
                        }
                      ],
                      "has_more": false,
                      "next_cursor": null
                    }
                    """);

            // when
            String markdown = client.fetchPageMarkdown("token-1", "page-1");

            // then - child_page(b3)의 children은 요청 자체가 없어야 한다
            assertThat(markdown).isEqualTo("# 제목\n\n토글\n\n  토글 안 내용");
            assertThat(server.requestCount("/v1/blocks/b3/children")).isEqualTo(0);
        }
    }

    record RecordedRequest(String method, String path, String authorization, String body) {
    }

    static class FakeNotionServer {

        private final HttpServer httpServer;
        private final Map<String, Deque<Response>> responses = new HashMap<>();
        private final List<RecordedRequest> requests = new ArrayList<>();

        record Response(int status, String body) {
        }

        FakeNotionServer() throws IOException {
            httpServer = HttpServer.create(new InetSocketAddress(0), 0);
            httpServer.createContext("/", exchange -> {
                String path = exchange.getRequestURI().getPath();
                String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                requests.add(new RecordedRequest(
                        exchange.getRequestMethod(), path,
                        exchange.getRequestHeaders().getFirst("Authorization"), body));

                Deque<Response> queue = responses.get(path);
                Response response = (queue == null || queue.isEmpty())
                        ? new Response(404, "{\"code\":\"object_not_found\"}")
                        : queue.poll();
                byte[] bytes = response.body().getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(response.status(), bytes.length);
                exchange.getResponseBody().write(bytes);
                exchange.close();
            });
            httpServer.start();
        }

        String baseUrl() {
            return "http://localhost:" + httpServer.getAddress().getPort();
        }

        void enqueue(String path, String body) {
            responses.computeIfAbsent(path, k -> new ArrayDeque<>()).add(new Response(200, body));
        }

        void enqueueError(String path, int status, String body) {
            responses.computeIfAbsent(path, k -> new ArrayDeque<>()).add(new Response(status, body));
        }

        RecordedRequest lastRequest(String path) {
            return requests.reversed().stream()
                    .filter(r -> r.path().equals(path))
                    .findFirst()
                    .orElseThrow();
        }

        long requestCount(String path) {
            return requests.stream().filter(r -> r.path().equals(path)).count();
        }

        void stop() {
            httpServer.stop(0);
        }
    }
}
