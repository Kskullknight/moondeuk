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

// 워크벤치 보조 API — 설정(무인증)·내 마크다운 파일 목록(인증). 정적 페이지는 삭제됨(develop 개발자 콘솔로 대체)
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
                    .andExpect(jsonPath("$.pipelines", hasItems("baseline", "refine", "semantic")))
                    .andExpect(jsonPath("$.summaryModels", hasItems("test.summary-model", "other.summary-model")))
                    .andExpect(jsonPath("$.generationModels", hasItems("test.generation-model")))
                    .andExpect(jsonPath("$.defaultGenerationModel").value("us.anthropic.claude-sonnet-4-5-20250929-v1:0"));
        }

        @Test
        void 정적_워크벤치_페이지는_더_이상_서빙하지_않는다() throws Exception {
            // 페이지는 develop 의 개발자 콘솔(workbench/ui, 로컬 전용)로 대체됐다 — 배포 환경엔 파일이 없어 404
            mockMvc.perform(get("/workbench/index.html")).andExpect(status().isNotFound());
            mockMvc.perform(get("/workbench")).andExpect(status().isNotFound());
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
