package kr.moondeuk.api.connection.infrastructure.notion;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.sun.net.httpserver.HttpServer;
import kr.moondeuk.api.connection.exception.NotionApiException;
import kr.moondeuk.api.connection.exception.NotionUnauthorizedException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.web.client.RestClient;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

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
                null, server.baseUrl(), null, Duration.ofMinutes(10), "test-secret-key-32bytes-minimum!!",
                null);
        RestClient restClient = RestClient.builder()
                .baseUrl(properties.baseUrl())
                .defaultHeader("Notion-Version", properties.apiVersion())
                .build();
        client = new RestClientNotionApiClient(restClient, properties);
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
        void 커서_페이지네이션을_따라가며_모든_페이지를_수집한다() {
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
            server.enqueue("/v1/data_sources/ds-1/query",
                    "{\"results\": [], \"has_more\": false, \"next_cursor\": null}");

            // when
            List<NotionPageNode> nodes = client.searchAllPages("token-1");

            // then - 계층 없이 페이지만 담고 data_source 컨테이너는 담지 않는다.
            // emoji icon만 문자열로 오고, external icon이나 icon 없음은 null이다
            assertThat(nodes).containsExactlyInAnyOrder(
                    new NotionPageNode("root-page", "공부 노트", "📔"),
                    new NotionPageNode("child-page", "1주차", null),
                    new NotionPageNode("row-page", "행 페이지", null));

            assertThat(server.lastRequest("/v1/search").body()).contains("\"start_cursor\":\"cursor-1\"");
            assertThat(server.lastRequest("/v1/search").authorization()).isEqualTo("Bearer token-1");
        }

        @Test
        void block에_중첩된_페이지도_수집한다() {
            // given - 토글·컬럼 안에 만든 페이지는 parent가 block_id로 온다. 계층이 없으니 배치 판정도 없다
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
            assertThat(nodes).containsExactlyInAnyOrder(
                    new NotionPageNode("root-page", "공부 노트", null),
                    new NotionPageNode("block-nested", "토글 속 페이지", null));
        }

        @Test
        void 휴지통_페이지는_수집에서_제외한다() {
            // given - 2026-03-11 버전에서 휴지통 판정은 in_trash 하나다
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
                        }
                      ],
                      "has_more": false,
                      "next_cursor": null
                    }
                    """);

            // when
            List<NotionPageNode> nodes = client.searchAllPages("token-1");

            // then
            assertThat(nodes).containsExactly(new NotionPageNode("root-page", "공부 노트", null));
        }

        @Test
        void 부분_결과_표시가_있으면_NotionApiException을_던진다() {
            // given - 노션이 서버 사정으로 일부 결과를 뺐다는 표시.
            // 불완전한 목록을 정상 수집으로 저장하면 "모든 페이지" 보장이 조용히 깨진다
            server.enqueue("/v1/search", """
                    {
                      "results": [
                        {
                          "object": "page", "id": "root-page",
                          "parent": {"type": "workspace", "workspace": true},
                          "properties": {"Name": {"type": "title", "title": [{"plain_text": "공부 노트"}]}}
                        }
                      ],
                      "has_more": false,
                      "next_cursor": null,
                      "request_status": {"incomplete_reason": "search_index_incomplete"}
                    }
                    """);

            // when & then
            assertThatThrownBy(() -> client.searchAllPages("token-1"))
                    .isInstanceOf(NotionApiException.class)
                    .hasMessageContaining("search_index_incomplete");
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

        // 노션 오류 본문은 원인 파악용으로 남기되, 이벤트(ERROR)가 아니라 브레드크럼(WARN)이어야 한다.
        // ERROR로 남기면 Sentry 이벤트가 생기고, 예외를 보고하는 핸들러(동기)·수집 서비스(비동기)와 겹쳐 한 장애에 이벤트가 두 개 생긴다.
        @Test
        void 노션_오류_응답_본문은_ERROR가_아닌_WARN으로_남긴다() {
            // given
            server.enqueueError("/v1/search", 500, "{\"code\":\"internal_server_error\"}");
            ListAppender<ILoggingEvent> logs = attachLogCapture();

            // when
            assertThatThrownBy(() -> client.searchAllPages("token-1"))
                    .isInstanceOf(NotionApiException.class);

            // then
            assertThat(logs.list)
                    .anySatisfy(event -> {
                        assertThat(event.getLevel()).isEqualTo(Level.WARN);
                        assertThat(event.getFormattedMessage()).contains("internal_server_error");
                    })
                    .noneMatch(event -> event.getLevel() == Level.ERROR);
        }
    }

    private static ListAppender<ILoggingEvent> attachLogCapture() {
        Logger logger = (Logger) LoggerFactory.getLogger(RestClientNotionApiClient.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        return appender;
    }

    @Nested
    class 데이터소스_행_확장 {

        static final String EMPTY_LIST = "{\"results\": [], \"has_more\": false, \"next_cursor\": null}";

        static String dataSource(String id) {
            return """
                    {
                      "object": "data_source", "id": "%s",
                      "parent": {"type": "database_id", "database_id": "db-1"},
                      "title": [{"plain_text": "정리 표"}]
                    }""".formatted(id);
        }

        static String rowPage(String id, String title) {
            return """
                    {
                      "object": "page", "id": "%s",
                      "parent": {"type": "data_source_id", "data_source_id": "ds-1"},
                      "properties": {"이름": {"type": "title", "title": [{"plain_text": "%s"}]}}
                    }""".formatted(id, title);
        }

        static String listResponse(String nextCursor, String... results) {
            return """
                    {"results": [%s], "has_more": %s, "next_cursor": %s}"""
                    .formatted(String.join(",", results), nextCursor != null,
                            nextCursor == null ? "null" : "\"" + nextCursor + "\"");
        }

        static String searchWith(String... results) {
            return listResponse(null, results);
        }

        @Test
        void 데이터소스의_행_페이지를_질의로_수집하고_컨테이너는_담지_않는다() {
            // given - search 인덱스에 행 페이지가 아직 없어도 질의로 직접 가져온다
            server.enqueue("/v1/search", searchWith("""
                    {
                      "object": "page", "id": "normal-page",
                      "parent": {"type": "workspace", "workspace": true},
                      "properties": {"Name": {"type": "title", "title": [{"plain_text": "일반 페이지"}]}}
                    }""", dataSource("ds-1")));
            server.enqueue("/v1/data_sources/ds-1/query",
                    listResponse(null, rowPage("row-1", "행 하나"), """
                            {
                              "object": "page", "id": "row-2",
                              "icon": {"type": "emoji", "emoji": "📊"},
                              "parent": {"type": "data_source_id", "data_source_id": "ds-1"},
                              "properties": {"이름": {"type": "title", "title": [{"plain_text": "행 둘"}]}}
                            }"""));

            // when
            List<NotionPageNode> nodes = client.searchAllPages("token-1");

            // then
            assertThat(nodes).containsExactlyInAnyOrder(
                    new NotionPageNode("normal-page", "일반 페이지", null),
                    new NotionPageNode("row-1", "행 하나", null),
                    new NotionPageNode("row-2", "행 둘", "📊"));

            RecordedRequest request = server.lastRequest("/v1/data_sources/ds-1/query");
            assertThat(request.authorization()).isEqualTo("Bearer token-1");
            assertThat(request.body()).contains("\"page_size\":100");
        }

        @Test
        void 질의_커서_페이지네이션을_따라간다() {
            // given
            server.enqueue("/v1/search", searchWith(dataSource("ds-1")));
            server.enqueue("/v1/data_sources/ds-1/query",
                    listResponse("ds-cursor-1", rowPage("row-a", "앞 행")));
            server.enqueue("/v1/data_sources/ds-1/query",
                    listResponse(null, rowPage("row-b", "뒷 행")));

            // when
            List<NotionPageNode> nodes = client.searchAllPages("token-1");

            // then
            assertThat(nodes).containsExactlyInAnyOrder(
                    new NotionPageNode("row-a", "앞 행", null),
                    new NotionPageNode("row-b", "뒷 행", null));
            assertThat(server.requestCount("/v1/data_sources/ds-1/query")).isEqualTo(2);
            assertThat(server.lastRequest("/v1/data_sources/ds-1/query").body())
                    .contains("\"start_cursor\":\"ds-cursor-1\"");
        }

        @Test
        void 질의_중간_페이지가_실패하면_전체_수집이_실패한다() {
            // given - 일부 행만 남긴 채 성공 처리하면 전체 교체 저장에서 기존 캐시가 파괴된다
            server.enqueue("/v1/search", searchWith(dataSource("ds-1")));
            server.enqueue("/v1/data_sources/ds-1/query",
                    listResponse("ds-cursor-1", rowPage("row-a", "앞 행")));
            server.enqueueError("/v1/data_sources/ds-1/query", 500, "{\"code\":\"internal_server_error\"}");

            // when & then
            assertThatThrownBy(() -> client.searchAllPages("token-1"))
                    .isInstanceOf(NotionApiException.class);
        }

        @Test
        void search와_질의에_같은_페이지가_있으면_질의_결과를_우선한다() {
            // given - search 인덱스가 지연됐다는 전제이므로 질의 쪽 제목·아이콘이 더 최신이다
            server.enqueue("/v1/search", searchWith(
                    rowPage("row-1", "옛 제목"), dataSource("ds-1")));
            server.enqueue("/v1/data_sources/ds-1/query",
                    listResponse(null, rowPage("row-1", "새 제목"), rowPage("row-2", "행 둘")));

            // when
            List<NotionPageNode> nodes = client.searchAllPages("token-1");

            // then - 중복 없이 한 건, 값은 질의 결과
            assertThat(nodes).containsExactlyInAnyOrder(
                    new NotionPageNode("row-1", "새 제목", null),
                    new NotionPageNode("row-2", "행 둘", null));
        }

        @Test
        void 질의_결과의_중첩_데이터소스도_재귀로_확장하고_중복_질의는_하지_않는다() {
            // given - Wiki 데이터소스 질의 결과에는 하위 data_source가 섞여 올 수 있다.
            // ds-2는 search와 ds-1 질의 양쪽에서 발견되지만 한 번만 질의해야 한다
            server.enqueue("/v1/search", searchWith(dataSource("ds-1"), dataSource("ds-2")));
            server.enqueue("/v1/data_sources/ds-1/query",
                    listResponse(null, rowPage("row-1", "위키 행"), dataSource("ds-2")));
            server.enqueue("/v1/data_sources/ds-2/query",
                    listResponse(null, rowPage("row-2", "중첩 행")));

            // when
            List<NotionPageNode> nodes = client.searchAllPages("token-1");

            // then
            assertThat(nodes).containsExactlyInAnyOrder(
                    new NotionPageNode("row-1", "위키 행", null),
                    new NotionPageNode("row-2", "중첩 행", null));
            assertThat(server.requestCount("/v1/data_sources/ds-1/query")).isEqualTo(1);
            assertThat(server.requestCount("/v1/data_sources/ds-2/query")).isEqualTo(1);
        }

        @Test
        void 접근_불가_404_데이터소스는_건너뛰고_계속한다() {
            // given - 미공유 데이터소스는 계약 대상이 아니다. 그 하나 때문에 전체를 실패시키지 않는다
            server.enqueue("/v1/search", searchWith("""
                    {
                      "object": "page", "id": "normal-page",
                      "parent": {"type": "workspace", "workspace": true},
                      "properties": {"Name": {"type": "title", "title": [{"plain_text": "일반 페이지"}]}}
                    }""", dataSource("ds-1"), dataSource("ds-2")));
            server.enqueueError("/v1/data_sources/ds-1/query", 404, "{\"code\":\"object_not_found\"}");
            server.enqueue("/v1/data_sources/ds-2/query",
                    listResponse(null, rowPage("row-2", "행 둘")));

            // when
            List<NotionPageNode> nodes = client.searchAllPages("token-1");

            // then
            assertThat(nodes).containsExactlyInAnyOrder(
                    new NotionPageNode("normal-page", "일반 페이지", null),
                    new NotionPageNode("row-2", "행 둘", null));
        }

        @Test
        void 질의가_400이면_NotionApiException을_던진다() {
            // given - 잘못된 요청은 구현 오류다. 건너뛰면 실패가 조용히 묻힌다
            server.enqueue("/v1/search", searchWith(dataSource("ds-1")));
            server.enqueueError("/v1/data_sources/ds-1/query", 400, "{\"code\":\"validation_error\"}");

            // when & then
            assertThatThrownBy(() -> client.searchAllPages("token-1"))
                    .isInstanceOf(NotionApiException.class);
        }

        @Test
        void 질의가_403이면_NotionApiException을_던진다() {
            // given - read content capability 부족은 통합 설정 문제다
            server.enqueue("/v1/search", searchWith(dataSource("ds-1")));
            server.enqueueError("/v1/data_sources/ds-1/query", 403, "{\"code\":\"restricted_resource\"}");

            // when & then
            assertThatThrownBy(() -> client.searchAllPages("token-1"))
                    .isInstanceOf(NotionApiException.class);
        }

        @Test
        void 질의가_401이면_NotionUnauthorizedException을_던진다() {
            // given - 토큰 자체가 무효인 것이므로 데이터소스 건너뛰기로 흡수하면 안 된다
            server.enqueue("/v1/search", searchWith(dataSource("ds-1")));
            server.enqueueError("/v1/data_sources/ds-1/query", 401, "{\"code\":\"unauthorized\"}");

            // when & then
            assertThatThrownBy(() -> client.searchAllPages("revoked-token"))
                    .isInstanceOf(NotionUnauthorizedException.class);
        }

        @Test
        void 질의_결과의_휴지통_행은_제외한다() {
            // given
            server.enqueue("/v1/search", searchWith(dataSource("ds-1")));
            server.enqueue("/v1/data_sources/ds-1/query",
                    listResponse(null, rowPage("row-1", "남는 행"), """
                            {
                              "object": "page", "id": "trashed-row", "in_trash": true,
                              "parent": {"type": "data_source_id", "data_source_id": "ds-1"},
                              "properties": {"이름": {"type": "title", "title": [{"plain_text": "버린 행"}]}}
                            }"""));

            // when
            List<NotionPageNode> nodes = client.searchAllPages("token-1");

            // then
            assertThat(nodes).containsExactly(new NotionPageNode("row-1", "남는 행", null));
        }

        @Test
        void 휴지통_데이터소스는_질의하지_않는다() {
            // given
            server.enqueue("/v1/search", searchWith("""
                    {
                      "object": "data_source", "id": "ds-1", "in_trash": true,
                      "parent": {"type": "database_id", "database_id": "db-1"},
                      "title": [{"plain_text": "버린 표"}]
                    }"""));

            // when
            List<NotionPageNode> nodes = client.searchAllPages("token-1");

            // then
            assertThat(nodes).isEmpty();
            assertThat(server.requestCount("/v1/data_sources/ds-1/query")).isZero();
        }

        @Test
        void 질의_응답에_부분_결과_표시가_있으면_NotionApiException을_던진다() {
            // given - 질의 응답도 불완전하면 "모든 페이지" 보장이 깨진다. search와 같은 정책
            server.enqueue("/v1/search", searchWith(dataSource("ds-1")));
            server.enqueue("/v1/data_sources/ds-1/query", """
                    {
                      "results": [],
                      "has_more": false,
                      "next_cursor": null,
                      "request_status": {"incomplete_reason": "max_results_exceeded"}
                    }
                    """);

            // when & then
            assertThatThrownBy(() -> client.searchAllPages("token-1"))
                    .isInstanceOf(NotionApiException.class)
                    .hasMessageContaining("max_results_exceeded");
        }

        @Test
        void 질의_호출_상한을_넘으면_NotionApiException을_던진다() {
            // given - 폭주 방지선(200회)에 걸렸다는 것은 목록이 불완전하다는 뜻이므로 실패시킨다
            server.enqueue("/v1/search", searchWith(dataSource("ds-1")));
            for (int i = 0; i < 200; i++) {
                server.enqueue("/v1/data_sources/ds-1/query", listResponse("c-" + i));
            }

            // when & then
            assertThatThrownBy(() -> client.searchAllPages("token-1"))
                    .isInstanceOf(NotionApiException.class);
            assertThat(server.requestCount("/v1/data_sources/ds-1/query")).isEqualTo(200);
        }

        @Test
        void has_more가_true여도_next_cursor가_없으면_종료한다() {
            // given - 비정상 응답으로 무한 루프에 빠지지 않는다 (search 루프와 같은 방어)
            server.enqueue("/v1/search", searchWith(dataSource("ds-1")));
            server.enqueue("/v1/data_sources/ds-1/query", """
                    {"results": [%s], "has_more": true, "next_cursor": null}"""
                    .formatted(rowPage("row-1", "행 하나")));

            // when
            List<NotionPageNode> nodes = client.searchAllPages("token-1");

            // then
            assertThat(nodes).containsExactly(new NotionPageNode("row-1", "행 하나", null));
            assertThat(server.requestCount("/v1/data_sources/ds-1/query")).isEqualTo(1);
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
                    new NotionPageNode("found-page", "3주차 정리", "📌"));
            assertThat(server.requestCount("/v1/search")).isEqualTo(1);
            assertThat(server.lastRequest("/v1/search").body()).contains("\"query\":\"3주차\"");
        }

        @Test
        void 검색_결과에서_휴지통_페이지만_제외하고_block에_중첩된_페이지는_포함한다() {
            // given - 목록과 검색은 같은 포함 범위를 가져야 한다 (계층 없음 → 배치 제외 없음)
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
                    new NotionPageNode("found-page", "3주차 정리", null),
                    new NotionPageNode("block-nested", "3주차 토글", null));
        }

        @Test
        void 검색은_부분_결과_표시가_있어도_받은_결과를_그대로_반환한다() {
            // given - 실시간 검색은 부분 결과라도 보여주는 편이 낫다. 수집(searchAllPages)과 다른 정책
            server.enqueue("/v1/search", """
                    {
                      "results": [
                        {
                          "object": "page", "id": "found-page",
                          "parent": {"type": "page_id", "page_id": "root-page"},
                          "properties": {"Name": {"type": "title", "title": [{"plain_text": "3주차 정리"}]}}
                        }
                      ],
                      "has_more": false,
                      "next_cursor": null,
                      "request_status": {"incomplete_reason": "search_index_incomplete"}
                    }
                    """);

            // when
            List<NotionPageNode> nodes = client.searchPagesByQuery("token-1", "3주차");

            // then
            assertThat(nodes).containsExactly(new NotionPageNode("found-page", "3주차 정리", null));
        }
    }

    @Nested
    class 페이지_마크다운_추출 {

        // 태그 속 fragment는 하이픈이 없고 unknown_block_ids는 하이픈이 있다 — 정규화해서 대조해야 한다
        static final String BLOCK_ID = "1a2b3c4d-5e6f-7081-9202-a3b4c5d6e7f8";
        static final String BLOCK_FRAGMENT = "1a2b3c4d5e6f70819202a3b4c5d6e7f8";

        static String markdownResponse(String markdown, String... unknownBlockIds) {
            String ids = Arrays.stream(unknownBlockIds)
                    .map(id -> "\"" + id + "\"")
                    .collect(Collectors.joining(","));
            return """
                    {
                      "object": "page_markdown",
                      "id": "page-1",
                      "markdown": "%s",
                      "truncated": %s,
                      "unknown_block_ids": [%s]
                    }
                    """.formatted(escape(markdown), unknownBlockIds.length > 0, ids);
        }

        static String escape(String raw) {
            return raw.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n").replace("\t", "\\t");
        }

        @Test
        void 마크다운_엔드포인트를_한_번_호출해_본문을_받는다() {
            // given
            server.enqueue("/v1/pages/page-1/markdown", markdownResponse("# 제목\n본문"));

            // when
            NotionPageMarkdown result = client.fetchPageMarkdown("token-1", "page-1");

            // then - 블록 트리 순회 없이 단일 호출로 끝난다
            assertThat(result.markdown()).isEqualTo("# 제목\n본문");
            assertThat(result.isComplete()).isTrue();
            assertThat(server.requestCount("/v1/pages/page-1/markdown")).isEqualTo(1);
            assertThat(server.lastRequest("/v1/pages/page-1/markdown").authorization()).isEqualTo("Bearer token-1");
        }

        @Test
        void include_transcript를_설정값대로_전달한다() {
            // given
            server.enqueue("/v1/pages/page-1/markdown", markdownResponse("본문"));

            // when
            client.fetchPageMarkdown("token-1", "page-1");

            // then
            assertThat(server.lastRequest("/v1/pages/page-1/markdown").query())
                    .isEqualTo("include_transcript=false");
        }

        @Test
        void truncated면_unknown_블록을_조회해_태그_자리에_끼워_넣는다() {
            // given
            server.enqueue("/v1/pages/page-1/markdown", markdownResponse(
                    "# 제목\n<unknown url=\"https://notion.com/abc#" + BLOCK_FRAGMENT + "\"/>\n끝",
                    BLOCK_ID));
            server.enqueue("/v1/pages/" + BLOCK_ID + "/markdown", markdownResponse("잘렸던 내용"));

            // when
            NotionPageMarkdown result = client.fetchPageMarkdown("token-1", "page-1");

            // then
            assertThat(result.markdown()).isEqualTo("# 제목\n잘렸던 내용\n끝");
            assertThat(result.isComplete()).isTrue();
        }

        @Test
        void 후속_응답이_또_truncated면_재귀로_해소한다() {
            // given
            String innerId = "2b3c4d5e-6f70-8192-a3b4-c5d6e7f80912";
            String innerFragment = "2b3c4d5e6f708192a3b4c5d6e7f80912";
            server.enqueue("/v1/pages/page-1/markdown", markdownResponse(
                    "겉<unknown url=\"https://notion.so/abc#" + BLOCK_FRAGMENT + "\"/>", BLOCK_ID));
            server.enqueue("/v1/pages/" + BLOCK_ID + "/markdown", markdownResponse(
                    "중간<unknown url=\"https://notion.so/abc#" + innerFragment + "\"/>", innerId));
            server.enqueue("/v1/pages/" + innerId + "/markdown", markdownResponse("속"));

            // when
            NotionPageMarkdown result = client.fetchPageMarkdown("token-1", "page-1");

            // then
            assertThat(result.markdown()).isEqualTo("겉중간속");
            assertThat(result.isComplete()).isTrue();
        }

        @Test
        void 같은_unknown_ID가_여러_번_나와도_조회는_한_번만_하고_모두_치환한다() {
            // given
            String tag = "<unknown url=\"https://notion.com/abc#" + BLOCK_FRAGMENT + "\"/>";
            server.enqueue("/v1/pages/page-1/markdown",
                    markdownResponse(tag + "\n" + tag, BLOCK_ID, BLOCK_ID));
            server.enqueue("/v1/pages/" + BLOCK_ID + "/markdown", markdownResponse("내용"));

            // when
            NotionPageMarkdown result = client.fetchPageMarkdown("token-1", "page-1");

            // then
            assertThat(result.markdown()).isEqualTo("내용\n내용");
            assertThat(server.requestCount("/v1/pages/" + BLOCK_ID + "/markdown")).isEqualTo(1);
        }

        @Test
        void 호스트와_속성_순서가_달라도_fragment_UUID로_매칭한다() {
            // given - alt가 앞에 오고 호스트가 app.notion.com이어도 같은 블록이다
            server.enqueue("/v1/pages/page-1/markdown", markdownResponse(
                    "<unknown alt=\"제목 없음\" url=\"https://app.notion.com/p/xyz#" + BLOCK_FRAGMENT + "\"/>",
                    BLOCK_ID));
            server.enqueue("/v1/pages/" + BLOCK_ID + "/markdown", markdownResponse("내용"));

            // when
            NotionPageMarkdown result = client.fetchPageMarkdown("token-1", "page-1");

            // then
            assertThat(result.markdown()).isEqualTo("내용");
        }

        @Test
        void 목록_안의_태그를_치환할_때_들여쓰기를_보존한다() {
            // given
            server.enqueue("/v1/pages/page-1/markdown", markdownResponse(
                    "- 상위\n\t- <unknown url=\"https://notion.com/abc#" + BLOCK_FRAGMENT + "\"/>",
                    BLOCK_ID));
            server.enqueue("/v1/pages/" + BLOCK_ID + "/markdown", markdownResponse("첫 줄\n둘째 줄"));

            // when
            NotionPageMarkdown result = client.fetchPageMarkdown("token-1", "page-1");

            // then - 두 번째 줄도 같은 깊이에 놓여야 목록 구조가 깨지지 않는다
            assertThat(result.markdown()).isEqualTo("- 상위\n\t- 첫 줄\n\t둘째 줄");
        }

        @Test
        void 후속_조회가_404면_태그를_남기고_해소하지_못한_블록으로_보고한다() {
            // given - 권한 없는 블록. 지워버리면 누락 흔적까지 사라진다
            String tag = "<unknown url=\"https://notion.com/abc#" + BLOCK_FRAGMENT + "\"/>";
            server.enqueue("/v1/pages/page-1/markdown", markdownResponse("앞\n" + tag, BLOCK_ID));
            server.enqueueError("/v1/pages/" + BLOCK_ID + "/markdown", 404, "{\"code\":\"object_not_found\"}");

            // when
            NotionPageMarkdown result = client.fetchPageMarkdown("token-1", "page-1");

            // then
            assertThat(result.markdown()).contains(tag);
            assertThat(result.isComplete()).isFalse();
            assertThat(result.unresolvedBlocks()).hasSize(1);
            assertThat(result.unresolvedBlocks().get(0).blockId()).isEqualTo(BLOCK_ID);
            assertThat(result.unresolvedBlocks().get(0).notionUrl())
                    .isEqualTo("https://notion.com/abc#" + BLOCK_FRAGMENT);
        }

        @Test
        void 태그를_찾지_못하면_말미에_붙이지_않고_해소하지_못한_블록으로_보고한다() {
            // given - 위치를 모르는 내용을 문서 끝에 붙이면 문맥이 뒤틀린다
            server.enqueue("/v1/pages/page-1/markdown", markdownResponse("태그 없는 본문", BLOCK_ID));

            // when
            NotionPageMarkdown result = client.fetchPageMarkdown("token-1", "page-1");

            // then
            assertThat(result.markdown()).isEqualTo("태그 없는 본문");
            assertThat(result.unresolvedBlocks()).extracting("blockId").containsExactly(BLOCK_ID);
            assertThat(server.requestCount("/v1/pages/" + BLOCK_ID + "/markdown")).isZero();
        }

        @Test
        void 요청_한도에_걸리면_RestClient가_Retry_After_뒤에_재시도해_성공한다() {
            // given - 잘린 페이지는 후속 호출이 연쇄되어 레이트리밋에 걸릴 여지가 있다.
            // 429 재시도는 RestClient가 Retry-After를 존중해 이미 해준다(직접 감싸면 요청이 곱해진다).
            server.enqueueError("/v1/pages/page-1/markdown", 429, "{\"code\":\"rate_limited\"}",
                    Map.of("Retry-After", "0"));
            server.enqueue("/v1/pages/page-1/markdown", markdownResponse("본문"));

            // when
            NotionPageMarkdown result = client.fetchPageMarkdown("token-1", "page-1");

            // then - 429는 우리 코드까지 올라오지 않고 재시도로 흡수된다
            assertThat(result.markdown()).isEqualTo("본문");
            assertThat(server.servedStatuses).containsExactly(429, 200);
        }

        @Test
        void 재시도가_소진되어도_429면_NotionApiException을_던진다() {
            // given - 재시도 뒤에도 한도가 풀리지 않은 경우
            for (int i = 0; i < 5; i++) {
                server.enqueueError("/v1/pages/page-1/markdown", 429, "{\"code\":\"rate_limited\"}",
                        Map.of("Retry-After", "0"));
            }

            // when & then - 우리 쪽에서 덧붙여 재시도하지 않으므로 재시도 소진 지점에서 멈춘다
            assertThatThrownBy(() -> client.fetchPageMarkdown("token-1", "page-1"))
                    .isInstanceOf(NotionApiException.class);
            assertThat(server.servedStatuses).containsExactly(429, 429);
        }

        @Test
        void 중첩_깊이_상한을_넘으면_남은_블록을_해소하지_못한_블록으로_보고한다() {
            // given - 깊이 3까지만 따라간다. 4단계째 블록은 조회하지 않는다
            List<String> ids = List.of(
                    "aaaaaaaa-0000-0000-0000-000000000001",
                    "aaaaaaaa-0000-0000-0000-000000000002",
                    "aaaaaaaa-0000-0000-0000-000000000003",
                    "aaaaaaaa-0000-0000-0000-000000000004");
            server.enqueue("/v1/pages/page-1/markdown", markdownResponse(tagFor(ids.get(0)), ids.get(0)));
            for (int i = 0; i < 3; i++) {
                server.enqueue("/v1/pages/" + ids.get(i) + "/markdown",
                        markdownResponse(tagFor(ids.get(i + 1)), ids.get(i + 1)));
            }

            // when
            NotionPageMarkdown result = client.fetchPageMarkdown("token-1", "page-1");

            // then
            assertThat(result.unresolvedBlocks()).extracting("blockId").containsExactly(ids.get(3));
            assertThat(server.requestCount("/v1/pages/" + ids.get(3) + "/markdown")).isZero();
        }

        @Test
        void 누적_호출_상한에_도달하면_남은_블록을_해소하지_못한_블록으로_보고한다() {
            // given - 응답당 unknown_block_ids는 최대 100개다. 상한(200)을 넘는 팬아웃을 만든다
            List<String> ids = new ArrayList<>();
            StringBuilder body = new StringBuilder();
            for (int i = 0; i < 250; i++) {
                String id = "bbbbbbbb-0000-0000-0000-%012d".formatted(i);
                ids.add(id);
                body.append(tagFor(id));
            }
            server.enqueue("/v1/pages/page-1/markdown",
                    markdownResponse(body.toString(), ids.toArray(String[]::new)));
            ids.forEach(id -> server.enqueue("/v1/pages/" + id + "/markdown", markdownResponse("내용")));

            // when
            NotionPageMarkdown result = client.fetchPageMarkdown("token-1", "page-1");

            // then - 조용히 성공하지 않고 남은 블록을 보고한다
            assertThat(result.isComplete()).isFalse();
            assertThat(result.unresolvedBlocks()).hasSize(50);
        }

        @Test
        void 노션이_401을_반환하면_NotionUnauthorizedException을_던진다() {
            // given
            server.enqueueError("/v1/pages/page-1/markdown", 401, "{\"code\":\"unauthorized\"}");

            // when & then
            assertThatThrownBy(() -> client.fetchPageMarkdown("revoked-token", "page-1"))
                    .isInstanceOf(NotionUnauthorizedException.class);
        }

        @Test
        void 페이지_자체가_404면_NotionApiException을_던진다() {
            // given - 최초 조회의 404는 후속 블록 404와 달리 관용하지 않는다
            server.enqueueError("/v1/pages/page-1/markdown", 404, "{\"code\":\"object_not_found\"}");

            // when & then
            assertThatThrownBy(() -> client.fetchPageMarkdown("token-1", "page-1"))
                    .isInstanceOf(NotionApiException.class);
        }

        static String tagFor(String blockId) {
            return "<unknown url=\"https://notion.com/abc#" + blockId.replace("-", "") + "\"/>";
        }
    }

    @Nested
    class 페이지_단건_조회 {

        @Test
        void 페이지를_조회하면_id와_제목과_아이콘을_파싱한다() {
            // given
            server.enqueue("/v1/pages/page-1", """
                    {
                      "object": "page",
                      "id": "page-1",
                      "archived": false,
                      "in_trash": false,
                      "icon": {"type": "emoji", "emoji": "📘"},
                      "properties": {
                        "이름": {"type": "rich_text", "rich_text": []},
                        "제목": {"type": "title", "title": [
                          {"plain_text": "온보딩 "},
                          {"plain_text": "정리"}
                        ]}
                      }
                    }
                    """);

            // when
            Optional<NotionPageNode> result = client.fetchPage("token-1", "page-1");

            // then
            assertThat(result).hasValueSatisfying(node -> {
                assertThat(node.notionPageId()).isEqualTo("page-1");
                assertThat(node.title()).isEqualTo("온보딩 정리");
                assertThat(node.icon()).isEqualTo("📘");
            });
            assertThat(server.lastRequest("/v1/pages/page-1").authorization()).isEqualTo("Bearer token-1");
        }

        @Test
        void 노션이_404를_주면_빈_결과를_반환한다() {
            // given
            server.enqueueError("/v1/pages/ghost", 404, "{\"code\":\"object_not_found\"}");

            // when
            Optional<NotionPageNode> result = client.fetchPage("token-1", "ghost");

            // then - 페이지 없음은 실패가 아니라 "없다"는 정상 답이다
            assertThat(result).isEmpty();
        }

        @Test
        void 휴지통_페이지면_빈_결과를_반환한다() {
            // given - 수집(searchAllPages)이 휴지통을 제외하는 것과 같은 기준을 지킨다
            server.enqueue("/v1/pages/page-1", """
                    {
                      "object": "page",
                      "id": "page-1",
                      "archived": false,
                      "in_trash": true,
                      "properties": {
                        "제목": {"type": "title", "title": [{"plain_text": "지운 페이지"}]}
                      }
                    }
                    """);

            // when
            Optional<NotionPageNode> result = client.fetchPage("token-1", "page-1");

            // then
            assertThat(result).isEmpty();
        }

        @Test
        void 아카이브된_페이지면_빈_결과를_반환한다() {
            // given
            server.enqueue("/v1/pages/page-1", """
                    {
                      "object": "page",
                      "id": "page-1",
                      "archived": true,
                      "in_trash": false,
                      "properties": {
                        "제목": {"type": "title", "title": [{"plain_text": "보관 페이지"}]}
                      }
                    }
                    """);

            // when
            Optional<NotionPageNode> result = client.fetchPage("token-1", "page-1");

            // then
            assertThat(result).isEmpty();
        }

        @Test
        void 노션이_401을_주면_NotionUnauthorizedException을_던진다() {
            // given
            server.enqueueError("/v1/pages/page-1", 401, "{\"code\":\"unauthorized\"}");

            // when & then
            assertThatThrownBy(() -> client.fetchPage("revoked-token", "page-1"))
                    .isInstanceOf(NotionUnauthorizedException.class);
        }

        @Test
        void 노션이_500을_주면_NotionApiException을_던진다() {
            // given
            server.enqueueError("/v1/pages/page-1", 500, "{\"code\":\"internal_server_error\"}");

            // when & then
            assertThatThrownBy(() -> client.fetchPage("token-1", "page-1"))
                    .isInstanceOf(NotionApiException.class);
        }
    }

    record RecordedRequest(String method, String path, String query, String authorization, String body) {
    }

    static class FakeNotionServer {

        private final HttpServer httpServer;
        private final Map<String, Deque<Response>> responses = new HashMap<>();
        private final List<RecordedRequest> requests = Collections.synchronizedList(new ArrayList<>());
        final List<Integer> servedStatuses = Collections.synchronizedList(new ArrayList<>());

        record Response(int status, String body, Map<String, String> headers) {
        }

        FakeNotionServer() throws IOException {
            httpServer = HttpServer.create(new InetSocketAddress(0), 0);
            httpServer.createContext("/", exchange -> {
                String path = exchange.getRequestURI().getPath();
                String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                requests.add(new RecordedRequest(
                        exchange.getRequestMethod(), path, exchange.getRequestURI().getQuery(),
                        exchange.getRequestHeaders().getFirst("Authorization"), body));

                Deque<Response> queue = responses.get(path);
                Response response = (queue == null || queue.isEmpty())
                        ? new Response(404, "{\"code\":\"object_not_found\"}", Map.of())
                        : queue.poll();
                servedStatuses.add(response.status());
                byte[] bytes = response.body().getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                response.headers().forEach((name, value) -> exchange.getResponseHeaders().add(name, value));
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
            responses.computeIfAbsent(path, k -> new ArrayDeque<>()).add(new Response(200, body, Map.of()));
        }

        void enqueueError(String path, int status, String body) {
            enqueueError(path, status, body, Map.of());
        }

        void enqueueError(String path, int status, String body, Map<String, String> headers) {
            responses.computeIfAbsent(path, k -> new ArrayDeque<>()).add(new Response(status, body, headers));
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
