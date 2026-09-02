package kr.moondeuk.api.connection.api;

import com.jayway.jsonpath.JsonPath;
import kr.moondeuk.api.connection.repository.NotionPageRepository;
import kr.moondeuk.api.review.quiz.domain.QuizCommand;
import kr.moondeuk.api.review.quiz.domain.QuizFolder;
import kr.moondeuk.api.review.quiz.domain.QuizFolderSource;
import kr.moondeuk.api.review.quiz.domain.SourceType;
import kr.moondeuk.api.review.quiz.repository.QuizFolderRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import kr.moondeuk.api.support.AbstractApiIntegrationTest;
import org.springframework.test.web.servlet.MvcResult;

import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class ConnectionApiIntegrationTest extends AbstractApiIntegrationTest {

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
        void 콜백이_성공하면_앱복귀_페이지를_반환하고_커넥션이_COMPLETED로_수립된다() throws Exception {
            // given
            String accessToken = login("sub-conn-callback");
            String state = issueState(accessToken);

            // when
            MvcResult callback = mockMvc.perform(
                            get("/api/connections/notion/callback")
                                    .param("code", "auth-code-1")
                                    .param("state", state))
                    .andExpect(status().isOk())
                    .andExpect(content().contentTypeCompatibleWith(MediaType.TEXT_HTML))
                    .andReturn();

            // then
            String appLink = appLink(callback);
            assertThat(appLink).startsWith("moondeuk://connections/notion?status=success&connectionId=");
            String connectionId = appLink.substring(appLink.indexOf("connectionId=") + "connectionId=".length());

            MvcResult items = mockMvc.perform(get("/api/content/sources/notion/items")
                            .param("connectionId", connectionId)
                            .header("Authorization", "Bearer " + accessToken))
                    .andExpect(jsonPath("$.status").value("COMPLETED"))
                    .andReturn();
            int totalElements = JsonPath.read(items.getResponse().getContentAsString(), "$.totalElements");

            // 목록 응답의 페이지 수·동기화 상태는 items 조회와 같은 캐시를 본다
            mockMvc.perform(get("/api/connections")
                            .header("Authorization", "Bearer " + accessToken))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$[0].connectionId").value(connectionId))
                    .andExpect(jsonPath("$[0].workspaceId").value("ws-int-1"))
                    .andExpect(jsonPath("$[0].pageCount").value(totalElements))
                    .andExpect(jsonPath("$[0].syncStatus").value("COMPLETED"));
        }

        @Test
        void 사용자가_거부하면_denied_사유의_앱링크_페이지를_반환한다() throws Exception {
            // when
            MvcResult callback = mockMvc.perform(get("/api/connections/notion/callback")
                            .param("error", "access_denied")
                            .param("state", "any"))
                    .andExpect(status().isOk())
                    .andReturn();

            // then
            assertThat(appLink(callback))
                    .isEqualTo("moondeuk://connections/notion?status=error&reason=denied");
        }

        @Test
        void 모르는_state면_invalid_state_사유의_앱링크_페이지를_반환한다() throws Exception {
            // when
            MvcResult callback = mockMvc.perform(get("/api/connections/notion/callback")
                            .param("code", "auth-code-1")
                            .param("state", "unknown-state"))
                    .andExpect(status().isOk())
                    .andReturn();

            // then
            assertThat(appLink(callback))
                    .isEqualTo("moondeuk://connections/notion?status=error&reason=invalid_state");
        }

        @Test
        void 노션_토큰_교환이_실패하면_notion_error_사유의_앱링크_페이지를_반환한다() throws Exception {
            // given
            String accessToken = login("sub-conn-notionerr");
            String state = issueState(accessToken);
            NOTION.enqueueError("/v1/oauth/token", 400, "{\"error\":\"invalid_grant\"}");

            // when
            MvcResult callback = mockMvc.perform(get("/api/connections/notion/callback")
                            .param("code", "bad-code")
                            .param("state", state))
                    .andExpect(status().isOk())
                    .andReturn();

            // then
            assertThat(appLink(callback))
                    .isEqualTo("moondeuk://connections/notion?status=error&reason=notion_error");
        }
    }

    @Nested
    class 페이지_목록과_재동기화 {

        @Test
        void 캐시된_페이지를_평탄_목록으로_반환한다() throws Exception {
            // given
            String accessToken = login("sub-conn-pages");
            String connectionId = connect(accessToken);

            // when & then - 트리였다면 빠졌을 손자(grandchild-1)까지 계층 없이 전부 나온다
            mockMvc.perform(get("/api/content/sources/notion/items")
                            .param("connectionId", connectionId)
                            .header("Authorization", "Bearer " + accessToken))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.status").value("COMPLETED"))
                    .andExpect(jsonPath("$.lastSyncedAt").doesNotExist())
                    .andExpect(jsonPath("$.items.length()").value(3))
                    .andExpect(jsonPath("$.items[*].id").value(
                            org.hamcrest.Matchers.containsInAnyOrder("root-1", "child-1", "grandchild-1")))
                    .andExpect(jsonPath("$.items[0].title").isNotEmpty())
                    .andExpect(jsonPath("$.items[0].parentId").doesNotExist())
                    .andExpect(jsonPath("$.items[0].children").doesNotExist())
                    .andExpect(jsonPath("$.page").value(0))
                    .andExpect(jsonPath("$.size").value(100))
                    .andExpect(jsonPath("$.totalElements").value(3))
                    .andExpect(jsonPath("$.hasNext").value(false));
        }

        @Test
        void 페이지와_크기로_나눠_조회한다() throws Exception {
            // given - 기본 캐시 3건(루트 페이지·자식 페이지·손자 페이지), 제목 순 정렬
            String accessToken = login("sub-conn-paging");
            String connectionId = connect(accessToken);

            // when & then - 첫 페이지 2건 + 다음 페이지 있음
            mockMvc.perform(get("/api/content/sources/notion/items")
                            .param("connectionId", connectionId)
                            .param("page", "0")
                            .param("size", "2")
                            .header("Authorization", "Bearer " + accessToken))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.items.length()").value(2))
                    .andExpect(jsonPath("$.page").value(0))
                    .andExpect(jsonPath("$.size").value(2))
                    .andExpect(jsonPath("$.totalElements").value(3))
                    .andExpect(jsonPath("$.hasNext").value(true));

            // when & then - 마지막 페이지 1건
            mockMvc.perform(get("/api/content/sources/notion/items")
                            .param("connectionId", connectionId)
                            .param("page", "1")
                            .param("size", "2")
                            .header("Authorization", "Bearer " + accessToken))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.items.length()").value(1))
                    .andExpect(jsonPath("$.page").value(1))
                    .andExpect(jsonPath("$.hasNext").value(false));
        }

        @Test
        void 페이징_파라미터가_범위를_벗어나면_400을_반환한다() throws Exception {
            // given
            String accessToken = login("sub-conn-paging-400");
            String connectionId = connect(accessToken);

            // when & then
            mockMvc.perform(get("/api/content/sources/notion/items")
                            .param("connectionId", connectionId)
                            .param("page", "-1")
                            .header("Authorization", "Bearer " + accessToken))
                    .andExpect(status().isBadRequest());
            mockMvc.perform(get("/api/content/sources/notion/items")
                            .param("connectionId", connectionId)
                            .param("size", "0")
                            .header("Authorization", "Bearer " + accessToken))
                    .andExpect(status().isBadRequest());
            mockMvc.perform(get("/api/content/sources/notion/items")
                            .param("connectionId", connectionId)
                            .param("size", "201")
                            .header("Authorization", "Bearer " + accessToken))
                    .andExpect(status().isBadRequest());
        }

        @Test
        void 데이터소스_행_페이지는_질의로_포함하고_컨테이너와_휴지통_페이지는_제외한다() throws Exception {
            // given - 휴지통(in_trash)과 데이터베이스 컨테이너(data_source)만 빠져야 하고,
            // 컨테이너의 행 페이지는 search 인덱스에 없어도 확장 질의로 수집돼야 한다
            NOTION.enqueueError("/v1/search", 200, """
                    {
                      "results": [
                        {
                          "object": "page", "id": "root-1",
                          "parent": {"type": "workspace", "workspace": true},
                          "properties": {"Name": {"type": "title", "title": [{"plain_text": "루트 페이지"}]}}
                        },
                        {
                          "object": "page", "id": "child-1",
                          "parent": {"type": "page_id", "page_id": "root-1"},
                          "properties": {"Name": {"type": "title", "title": [{"plain_text": "자식 페이지"}]}}
                        },
                        {
                          "object": "page", "id": "block-nested",
                          "parent": {"type": "block_id", "block_id": "blk-1"},
                          "properties": {"Name": {"type": "title", "title": [{"plain_text": "토글 속 페이지"}]}}
                        },
                        {
                          "object": "page", "id": "trashed-1", "in_trash": true,
                          "parent": {"type": "workspace", "workspace": true},
                          "properties": {"Name": {"type": "title", "title": [{"plain_text": "버린 페이지"}]}}
                        },
                        {
                          "object": "data_source", "id": "ds-x",
                          "parent": {"type": "database_id", "database_id": "db-x"},
                          "database_parent": {"type": "block_id", "block_id": "blk-1"},
                          "title": [{"plain_text": "토글 속 표"}]
                        }
                      ],
                      "has_more": false,
                      "next_cursor": null
                    }
                    """);
            NOTION.enqueueError("/v1/data_sources/ds-x/query", 200, """
                    {
                      "results": [
                        {
                          "object": "page", "id": "row-x",
                          "parent": {"type": "data_source_id", "data_source_id": "ds-x"},
                          "properties": {"이름": {"type": "title", "title": [{"plain_text": "표 행 페이지"}]}}
                        }
                      ],
                      "has_more": false,
                      "next_cursor": null
                    }
                    """);
            String accessToken = login("sub-conn-exclude");
            String connectionId = connect(accessToken);

            // when & then
            mockMvc.perform(get("/api/content/sources/notion/items")
                            .param("connectionId", connectionId)
                            .header("Authorization", "Bearer " + accessToken))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.items.length()").value(4))
                    .andExpect(jsonPath("$.items[*].id").value(
                            org.hamcrest.Matchers.containsInAnyOrder(
                                    "root-1", "child-1", "block-nested", "row-x")));
        }

        @Test
        void 데이터소스_질의가_실패하면_동기화는_FAILED가_되고_기존_목록은_보존된다() throws Exception {
            // given - 1차 동기화로 기본 캐시 3건이 형성된 상태
            String accessToken = login("sub-conn-preserve");
            String connectionId = connect(accessToken);

            // 2차 동기화: search는 data_source를 주지만 그 질의가 서버 오류로 실패한다
            NOTION.enqueueError("/v1/search", 200, """
                    {
                      "results": [
                        {
                          "object": "data_source", "id": "ds-y",
                          "parent": {"type": "database_id", "database_id": "db-y"},
                          "title": [{"plain_text": "표"}]
                        }
                      ],
                      "has_more": false,
                      "next_cursor": null
                    }
                    """);
            NOTION.enqueueError("/v1/data_sources/ds-y/query", 500, "{\"code\":\"internal_server_error\"}");

            // when
            mockMvc.perform(post("/api/connections/" + connectionId + "/sync")
                            .header("Authorization", "Bearer " + accessToken))
                    .andExpect(status().isAccepted());

            // then - 불완전한 목록으로 교체하지 않고 기존 캐시를 지킨다
            mockMvc.perform(get("/api/content/sources/notion/items")
                            .param("connectionId", connectionId)
                            .header("Authorization", "Bearer " + accessToken))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.status").value("FAILED"))
                    .andExpect(jsonPath("$.items.length()").value(3))
                    .andExpect(jsonPath("$.items[*].id").value(
                            org.hamcrest.Matchers.containsInAnyOrder("root-1", "child-1", "grandchild-1")));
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
        void 검색_중_노션이_401이면_409를_반환한다() throws Exception {
            // given
            String accessToken = login("sub-conn-revoke");
            String connectionId = connect(accessToken);
            NOTION.enqueueError("/v1/search", 401, "{\"code\":\"unauthorized\"}");

            // when & then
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
            assertThat(pageRepository.findByConnectionId(connectionId, 0, 100).getContent()).isNotEmpty();

            // when
            mockMvc.perform(delete("/api/connections/" + connectionId)
                            .header("Authorization", "Bearer " + accessToken))
                    .andExpect(status().isNoContent());

            // then — 페이지 캐시 비고, 목록에서 사라짐
            assertThat(pageRepository.findByConnectionId(connectionId, 0, 100).getContent()).isEmpty();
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
                .andExpect(status().isOk())
                .andReturn();
        String appLink = appLink(callback);
        assertThat(appLink).contains("status=success");
        return appLink.substring(appLink.indexOf("connectionId=") + "connectionId=".length());
    }

    /** 앱 복귀 페이지 본문에서 딥링크(href)를 추출한다 */
    String appLink(MvcResult callback) throws Exception {
        String body = callback.getResponse().getContentAsString();
        Matcher matcher = Pattern.compile("href=\"(moondeuk://[^\"]+)\"").matcher(body);
        assertThat(matcher.find()).as("본문에 moondeuk:// 딥링크 href가 있어야 함").isTrue();
        return matcher.group(1);
    }

}
