package kr.moondeuk.api.content.api;

import com.jayway.jsonpath.JsonPath;
import kr.moondeuk.api.content.infrastructure.S3.S3UploadUrlIssuer;
import kr.moondeuk.api.support.AbstractApiIntegrationTest;
import kr.moondeuk.api.support.FakeS3UploadUrlIssuer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

// 실 S3 호출 금지 — S3ContentWriter/S3UploadUrlIssuer는 ApiTestConfig의 페이크 빈을 쓴다.
// presign→S3 PUT(외부)→complete 2단계 흐름을 컨트롤러 경계에서 검증한다.
class ContentApiIntegrationTest extends AbstractApiIntegrationTest {

    @Autowired
    S3UploadUrlIssuer uploadUrlIssuer;

    FakeS3UploadUrlIssuer fakeIssuer;

    @BeforeEach
    void resetIssuer() {
        fakeIssuer = (FakeS3UploadUrlIssuer) uploadUrlIssuer;
        fakeIssuer.objectPresent = true;
    }

    @Nested
    class 파일_업로드_프리사인드 {

        @Test
        void presign은_201과_contentId_uploadUrl을_반환한다() throws Exception {
            // given
            String accessToken = login("sub-presign");

            // when & then
            mockMvc.perform(post("/api/content/files/presign")
                            .header("Authorization", "Bearer " + accessToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"fileName\":\"note.md\",\"contentType\":\"text/markdown\"}"))
                    .andExpect(status().isCreated())
                    .andExpect(jsonPath("$.contentId").isNotEmpty())
                    .andExpect(jsonPath("$.uploadUrl").isNotEmpty())
                    .andExpect(jsonPath("$.expiresInSeconds").value(300));
        }

        @Test
        void presign은_지원하지_않는_확장자면_400을_반환한다() throws Exception {
            // given
            String accessToken = login("sub-presign-bad");

            // when & then
            mockMvc.perform(post("/api/content/files/presign")
                            .header("Authorization", "Bearer " + accessToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"fileName\":\"note.txt\",\"contentType\":\"text/plain\"}"))
                    .andExpect(status().isBadRequest());
        }

        @Test
        void complete는_업로드된_객체가_있으면_201과_콘텐츠를_반환한다() throws Exception {
            // given
            String accessToken = login("sub-complete");
            String contentId = JsonPath.read(presign(accessToken, "doc.pdf", "application/pdf"), "$.contentId");

            // when & then
            mockMvc.perform(post("/api/content/files/" + contentId + "/complete")
                            .header("Authorization", "Bearer " + accessToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"fileName\":\"doc.pdf\"}"))
                    .andExpect(status().isCreated())
                    .andExpect(jsonPath("$.fileId").value(contentId))
                    .andExpect(jsonPath("$.name").value("doc.pdf"))
                    .andExpect(jsonPath("$.fileType").value("PDF"))
                    .andExpect(jsonPath("$.url").isNotEmpty());
        }

        @Test
        void complete는_업로드된_객체가_없으면_400을_반환한다() throws Exception {
            // given
            String accessToken = login("sub-complete-missing");
            String contentId = JsonPath.read(presign(accessToken, "doc.pdf", "application/pdf"), "$.contentId");
            fakeIssuer.objectPresent = false;

            // when & then
            mockMvc.perform(post("/api/content/files/" + contentId + "/complete")
                            .header("Authorization", "Bearer " + accessToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"fileName\":\"doc.pdf\"}"))
                    .andExpect(status().isBadRequest());
        }

        private String presign(String accessToken, String fileName, String contentType) throws Exception {
            return mockMvc.perform(post("/api/content/files/presign")
                            .header("Authorization", "Bearer " + accessToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"fileName\":\"" + fileName + "\",\"contentType\":\"" + contentType + "\"}"))
                    .andExpect(status().isCreated())
                    .andReturn().getResponse().getContentAsString();
        }
    }
}
