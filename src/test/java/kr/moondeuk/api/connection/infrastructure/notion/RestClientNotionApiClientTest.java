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
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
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
