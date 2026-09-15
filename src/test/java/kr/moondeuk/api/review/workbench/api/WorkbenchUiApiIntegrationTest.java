package kr.moondeuk.api.review.workbench.api;

import kr.moondeuk.api.content.domain.Content;
import kr.moondeuk.api.content.domain.FileType;
import kr.moondeuk.api.content.repository.ContentRepository;
import kr.moondeuk.api.support.AbstractApiIntegrationTest;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.UUID;

import static org.hamcrest.Matchers.hasItems;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

// 브라우저 UI(static/workbench/index.html)가 쓰는 보조 API — 설정(무인증)·내 마크다운 파일 목록(인증)
class WorkbenchUiApiIntegrationTest extends AbstractApiIntegrationTest {

    @Autowired
    ContentRepository contentRepository;

    private void seed(String memberId, String name, FileType type) {
        contentRepository.save(Content.create(UUID.randomUUID().toString(), memberId, name, type, 10L,
                "https://test-bucket.s3.us-east-1.amazonaws.com/" + UUID.randomUUID()));
    }

    @Nested
    class 설정 {

        @Test
        void 구글_클라이언트_ID와_등록된_파이프라인을_인증_없이_반환한다() throws Exception {
            mockMvc.perform(get("/api/workbench/config"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.googleClientId").value("test-workbench-client-id.apps.googleusercontent.com"))
                    .andExpect(jsonPath("$.pipelines", hasItems("baseline", "cluster", "refine", "semantic")))
                    .andExpect(jsonPath("$.summaryModels", hasItems("test.summary-model", "other.summary-model")))
                    .andExpect(jsonPath("$.generationModels", hasItems("test.generation-model")))
                    .andExpect(jsonPath("$.defaultGenerationModel").value("us.anthropic.claude-sonnet-4-5-20250929-v1:0"));
        }

        @Test
        void 정적_UI_페이지는_인증_없이_열린다() throws Exception {
            // 정적 리소스 응답엔 charset이 없어 MockMvc 기본 디코딩(ISO-8859-1)이 한글을 깨뜨린다 — 바이트를 UTF-8로 읽는다
            String html = mockMvc.perform(get("/workbench/index.html"))
                    .andExpect(status().isOk())
                    .andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
            org.assertj.core.api.Assertions.assertThat(html).contains("워크벤치").contains("/api/workbench/config");
            // 디렉터리 경로는 index.html로 리다이렉트 (정적 핸들러는 하위 디렉터리 welcome page를 안 연다)
            mockMvc.perform(get("/workbench/")).andExpect(status().is3xxRedirection());
            mockMvc.perform(get("/workbench")).andExpect(status().is3xxRedirection());
        }
    }

    @Nested
    class 파일_목록 {

        @Test
        void 내_마크다운_파일만_최신순으로_반환한다() throws Exception {
            // given
            String token = login("sub-workbench-files");
            String me = subjectOf(token);
            seed(me, "노트.md", FileType.MD);
            seed(me, "강의.pdf", FileType.PDF);
            seed("someone-else", "남의노트.md", FileType.MD);

            // when & then
            mockMvc.perform(get("/api/reviews/workbench/files").header("Authorization", "Bearer " + token))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.files.length()").value(1))
                    .andExpect(jsonPath("$.files[0].name").value("노트.md"))
                    .andExpect(jsonPath("$.files[0].fileId").isNotEmpty())
                    .andExpect(jsonPath("$.files[0].fileSize").value(10));
        }

        @Test
        void 인증_없이는_401() throws Exception {
            mockMvc.perform(get("/api/reviews/workbench/files")).andExpect(status().isUnauthorized());
        }
    }
}
