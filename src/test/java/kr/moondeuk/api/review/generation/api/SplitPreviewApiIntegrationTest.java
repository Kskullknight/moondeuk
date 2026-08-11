package kr.moondeuk.api.review.generation.api;

import kr.moondeuk.api.content.domain.Content;
import kr.moondeuk.api.content.domain.FileType;
import kr.moondeuk.api.content.repository.ContentRepository;
import kr.moondeuk.api.support.AbstractApiIntegrationTest;
import kr.moondeuk.api.support.FakeS3ContentReader;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;

import java.nio.charset.StandardCharsets;
import java.util.UUID;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

// 실 S3 호출 금지 — S3ContentReader는 페이크 빈으로 교체하고 URL별로 마크다운을 등록한다.
class SplitPreviewApiIntegrationTest extends AbstractApiIntegrationTest {

    @Autowired
    ContentRepository contentRepository;

    @Autowired
    FakeS3ContentReader s3ContentReader;

    private String seedMarkdown(String memberId, String markdown) {
        String url = "https://test-bucket.s3.us-east-1.amazonaws.com/member/" + memberId + "/"
                + UUID.randomUUID() + ".md";
        s3ContentReader.register(url, markdown.getBytes(StandardCharsets.UTF_8));
        Content content = contentRepository.save(Content.create(
                UUID.randomUUID().toString(), memberId, "노트.md", FileType.MD, 42L, url));
        return content.getId();
    }

    @Nested
    class 분할_미리보기 {

        @Test
        void 마크다운을_헤더_기준으로_분할해_chunk_목록을_반환한다() throws Exception {
            // given — 각 섹션을 min(300자) 이상으로 채워 병합 없이 헤더 절단 결과를 그대로 관찰한다
            String filler = "가".repeat(300);
            String token = login("sub-split-ok");
            String fileId = seedMarkdown(subjectOf(token),
                    "intro " + filler + "\n# A\nbodyA " + filler + "\n## B\nbodyB " + filler);

            // when & then
            mockMvc.perform(post("/api/reviews/split-preview")
                            .header("Authorization", "Bearer " + token)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                    {"fileId": "%s"}
                                    """.formatted(fileId)))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.chunks.length()").value(3))
                    .andExpect(jsonPath("$.chunks[0].text").value("intro " + filler))
                    .andExpect(jsonPath("$.chunks[1].text").value("# A\nbodyA " + filler))
                    .andExpect(jsonPath("$.chunks[2].text").value("## B\nbodyB " + filler))
                    .andExpect(jsonPath("$.chunks[0].tokens").doesNotExist());
        }

        @Test
        void 자잘한_섹션들은_헤더_계층에_따라_병합된다() throws Exception {
            // given — 모든 섹션이 min(300자) 미만이라 하나의 chunk로 병합된다
            String token = login("sub-split-merge");
            String fileId = seedMarkdown(subjectOf(token), "intro\n# A\nbodyA\n## B\nbodyB");

            // when & then
            mockMvc.perform(post("/api/reviews/split-preview")
                            .header("Authorization", "Bearer " + token)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                    {"fileId": "%s"}
                                    """.formatted(fileId)))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.chunks.length()").value(1))
                    .andExpect(jsonPath("$.chunks[0].text").value("intro\n\n# A\nbodyA\n\n## B\nbodyB"));
        }

        @Test
        void minChars_maxChars_오버라이드로_병합_기준을_바꿀_수_있다() throws Exception {
            // given — 기본값(min=300)이면 병합될 자잘한 섹션들이, minChars=1이면 전부 min 이상이라 그대로 남는다
            String token = login("sub-split-override");
            String fileId = seedMarkdown(subjectOf(token), "intro\n# A\nbodyA\n## B\nbodyB");

            // when & then
            mockMvc.perform(post("/api/reviews/split-preview")
                            .header("Authorization", "Bearer " + token)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                    {"fileId": "%s", "minChars": 1, "maxChars": 3000}
                                    """.formatted(fileId)))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.chunks.length()").value(3))
                    .andExpect(jsonPath("$.chunks[0].text").value("intro"))
                    .andExpect(jsonPath("$.chunks[1].text").value("# A\nbodyA"))
                    .andExpect(jsonPath("$.chunks[2].text").value("## B\nbodyB"));
        }

        @Test
        void 제거된_레거시_파라미터를_보내도_무시하고_동작한다() throws Exception {
            // given — 구 클라이언트 하위 호환: strategy/max/min/overlap은 조용히 무시된다
            String token = login("sub-split-legacy");
            String fileId = seedMarkdown(subjectOf(token), "# A\nbody");

            // when & then
            mockMvc.perform(post("/api/reviews/split-preview")
                            .header("Authorization", "Bearer " + token)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                    {"fileId": "%s", "strategy": "TOKEN", "max": 10, "min": 1, "overlap": 2}
                                    """.formatted(fileId)))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.chunks.length()").value(1))
                    .andExpect(jsonPath("$.chunks[0].text").value("# A\nbody"));
        }

        @Test
        void 큰_단일_섹션도_크기_분할_없이_한_chunk로_반환한다() throws Exception {
            // given — max(3,000자)를 훌쩍 넘는 섹션: 크기 기반 분할이 없다는 계약을 고정한다
            String token = login("sub-split-big");
            String fileId = seedMarkdown(subjectOf(token), "# 제목\n" + "가나다라 ".repeat(700));

            // when & then
            mockMvc.perform(post("/api/reviews/split-preview")
                            .header("Authorization", "Bearer " + token)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                    {"fileId": "%s"}
                                    """.formatted(fileId)))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.chunks.length()").value(1));
        }

        @Test
        void 헤더가_없는_문서는_전체가_한_chunk다() throws Exception {
            // given
            String token = login("sub-split-nohead");
            String fileId = seedMarkdown(subjectOf(token), "본문 첫 줄\n본문 둘째 줄");

            // when & then
            mockMvc.perform(post("/api/reviews/split-preview")
                            .header("Authorization", "Bearer " + token)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                    {"fileId": "%s"}
                                    """.formatted(fileId)))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.chunks.length()").value(1))
                    .andExpect(jsonPath("$.chunks[0].text").value("본문 첫 줄\n본문 둘째 줄"));
        }
    }

    @Nested
    class 실패 {

        @Test
        void fileId가_없으면_400을_반환한다() throws Exception {
            // given
            String token = login("sub-split-nofile");

            // when & then
            mockMvc.perform(post("/api/reviews/split-preview")
                            .header("Authorization", "Bearer " + token)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{}"))
                    .andExpect(status().isBadRequest());
        }

        @Test
        void fileId가_공백이면_400을_반환한다() throws Exception {
            // given
            String token = login("sub-split-blank");

            // when & then
            mockMvc.perform(post("/api/reviews/split-preview")
                            .header("Authorization", "Bearer " + token)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"fileId\": \"   \"}"))
                    .andExpect(status().isBadRequest());
        }

        @Test
        void maxChars가_minChars보다_작으면_400을_반환한다() throws Exception {
            // given
            String token = login("sub-split-badrange");
            String fileId = seedMarkdown(subjectOf(token), "# A\nbody");

            // when & then
            mockMvc.perform(post("/api/reviews/split-preview")
                            .header("Authorization", "Bearer " + token)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                    {"fileId": "%s", "minChars": 300, "maxChars": 100}
                                    """.formatted(fileId)))
                    .andExpect(status().isBadRequest());
        }

        @Test
        void 없는_파일이면_404를_반환한다() throws Exception {
            // given
            String token = login("sub-split-404");

            // when & then
            mockMvc.perform(post("/api/reviews/split-preview")
                            .header("Authorization", "Bearer " + token)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"fileId\": \"ghost-file\"}"))
                    .andExpect(status().isNotFound());
        }

        @Test
        void 소유자가_아니면_403을_반환한다() throws Exception {
            // given
            String ownerToken = login("sub-split-owner");
            String strangerToken = login("sub-split-stranger");
            String fileId = seedMarkdown(subjectOf(ownerToken), "# A\nbody");

            // when & then
            mockMvc.perform(post("/api/reviews/split-preview")
                            .header("Authorization", "Bearer " + strangerToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                    {"fileId": "%s"}
                                    """.formatted(fileId)))
                    .andExpect(status().isForbidden());
        }

        @Test
        void 마크다운이_아닌_파일이면_400을_반환한다() throws Exception {
            // given
            String token = login("sub-split-pdf");
            String memberId = subjectOf(token);
            Content pdf = contentRepository.save(Content.create(
                    UUID.randomUUID().toString(), memberId, "노트.pdf", FileType.PDF, 42L,
                    "https://test-bucket.s3.us-east-1.amazonaws.com/member/" + memberId + "/x.pdf"));

            // when & then
            mockMvc.perform(post("/api/reviews/split-preview")
                            .header("Authorization", "Bearer " + token)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                    {"fileId": "%s"}
                                    """.formatted(pdf.getId())))
                    .andExpect(status().isBadRequest());
        }
    }
}
