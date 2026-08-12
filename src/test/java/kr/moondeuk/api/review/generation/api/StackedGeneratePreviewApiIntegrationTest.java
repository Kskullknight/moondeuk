package kr.moondeuk.api.review.generation.api;

import kr.moondeuk.api.content.domain.Content;
import kr.moondeuk.api.content.domain.FileType;
import kr.moondeuk.api.content.repository.ContentRepository;
import kr.moondeuk.api.review.generation.infrastructure.ai.LlmClient;
import kr.moondeuk.api.support.AbstractApiIntegrationTest;
import kr.moondeuk.api.support.FakeLlmClient;
import kr.moondeuk.api.support.FakeS3ContentReader;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.MediaType;

import java.nio.charset.StandardCharsets;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

// 실 Bedrock·S3 호출 금지 — LlmClient는 ApiTestConfig의 FakeLlmClient(sdkBedrockLlmClient 이름 덮어쓰기),
// S3ContentReader는 FakeS3ContentReader를 쓴다 (SplitPreviewApiIntegrationTest와 동일 구성).
class StackedGeneratePreviewApiIntegrationTest extends AbstractApiIntegrationTest {

    @Autowired
    ContentRepository contentRepository;

    @Autowired
    FakeS3ContentReader s3ContentReader;

    @Autowired
    @Qualifier("sdkBedrockLlmClient")
    LlmClient llmClient;

    private String seedMarkdown(String memberId, String markdown) {
        String url = "https://test-bucket.s3.us-east-1.amazonaws.com/member/" + memberId + "/"
                + UUID.randomUUID() + ".md";
        s3ContentReader.register(url, markdown.getBytes(StandardCharsets.UTF_8));
        Content content = contentRepository.save(Content.create(
                UUID.randomUUID().toString(), memberId, "노트.md", FileType.MD, 42L, url));
        return content.getId();
    }

    @Nested
    class 적층_생성_미리보기 {

        @Test
        void 여러_청크_문서는_요약_단계를_거쳐_문항과_단계_메타를_반환한다() throws Exception {
            // given — 섹션 3개, 각각 병합 최소치(300자, PR #110)를 넘겨 청크 3개 유지 → 요약 2단계
            String token = login("sub-stacked-ok");
            String section = "본문 내용 채우기 ".repeat(40);  // 섹션당 ~400자
            String fileId = seedMarkdown(subjectOf(token),
                    "# A\n" + section + "\n## B\n" + section + "\n## C\n" + section);

            // when & then
            mockMvc.perform(post("/api/reviews/stacked-generate-preview")
                            .header("Authorization", "Bearer " + token)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                    {"fileId": "%s", "summaryModelId": "test.summary-model"}
                                    """.formatted(fileId)))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.chunkCount").value(3))
                    // 페이크 임베딩은 항상 같은 벡터 → 유사도 1 → 단일 세그먼트
                    .andExpect(jsonPath("$.segmentCount").value(1))
                    .andExpect(jsonPath("$.quizzes.length()").value(1))
                    .andExpect(jsonPath("$.quizzes[0].choices.length()").value(4))
                    // 단독 요약 1회 + 롤링 2회 (청크 3개 — 세그먼트 시작은 단독 요약)
                    .andExpect(jsonPath("$.steps.length()").value(3))
                    .andExpect(jsonPath("$.steps[0].modelId").value("test.summary-model"))
                    .andExpect(jsonPath("$.steps[0].segment").value(1))
                    .andExpect(jsonPath("$.steps[0].summary").isNotEmpty())
                    // 첫 쌍(청크1·2) 측정 1건 + 청크3 판정 1건
                    .andExpect(jsonPath("$.boundaries.length()").value(2))
                    .andExpect(jsonPath("$.boundaries[0].boundary").value(false))
                    .andExpect(jsonPath("$.boundaries[1].boundary").value(false));

            FakeLlmClient fake = (FakeLlmClient) llmClient;
            assertThat(fake.lastSummaryModelId).isEqualTo("test.summary-model");
            // 생성 입력은 요약(손실 압축)이 아니라 세그먼트 원본 청크다 (2026-08-12 변경)
            assertThat(fake.lastGeneratedMarkdown).contains("# A").contains("## C");
            assertThat(fake.lastGeneratedMarkdown).doesNotContain("가짜 요약");
        }

        @Test
        void 원문_직접_입력으로_업로드_없이_실행한다() throws Exception {
            // given — raw 경로: 파일 시딩 없이 요청 본문의 마크다운으로 바로 실행
            String token = login("sub-stacked-raw");
            String section = "본문 내용 채우기 ".repeat(40);
            String markdown = "# A\\n" + section + "\\n## B\\n" + section + "\\n## C\\n" + section;

            // when & then
            mockMvc.perform(post("/api/reviews/stacked-generate-preview/raw")
                            .header("Authorization", "Bearer " + token)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                    {"markdown": "%s", "summaryModelId": "test.summary-model"}
                                    """.formatted(markdown)))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.chunkCount").value(3))
                    .andExpect(jsonPath("$.steps.length()").value(3))
                    .andExpect(jsonPath("$.quizzes.length()").value(1));
        }

        @Test
        void 원문이_비어_있으면_400() throws Exception {
            String token = login("sub-stacked-raw-empty");

            mockMvc.perform(post("/api/reviews/stacked-generate-preview/raw")
                            .header("Authorization", "Bearer " + token)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                    {"markdown": " ", "summaryModelId": "test.summary-model"}
                                    """))
                    .andExpect(status().isBadRequest());
        }

        @Test
        void 청크가_하나인_문서는_요약_없이_원문으로_생성한다() throws Exception {
            // given — 헤더 없는 문서 → 청크 1개 → 요약 스킵
            String token = login("sub-stacked-single");
            String fileId = seedMarkdown(subjectOf(token), "헤더 없는 본문 전체");

            // when & then
            mockMvc.perform(post("/api/reviews/stacked-generate-preview")
                            .header("Authorization", "Bearer " + token)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                    {"fileId": "%s", "summaryModelId": "test.summary-model"}
                                    """.formatted(fileId)))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.chunkCount").value(1))
                    .andExpect(jsonPath("$.steps.length()").value(0))
                    .andExpect(jsonPath("$.quizzes.length()").value(1));

            FakeLlmClient fake = (FakeLlmClient) llmClient;
            assertThat(fake.lastGeneratedMarkdown).isEqualTo("헤더 없는 본문 전체");
        }
    }

    @Nested
    class 실패 {

        @Test
        void summaryModelId가_없으면_400을_반환한다() throws Exception {
            // given
            String token = login("sub-stacked-nomodel");
            String fileId = seedMarkdown(subjectOf(token), "# A\nbody");

            // when & then
            mockMvc.perform(post("/api/reviews/stacked-generate-preview")
                            .header("Authorization", "Bearer " + token)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                    {"fileId": "%s"}
                                    """.formatted(fileId)))
                    .andExpect(status().isBadRequest());
        }

        @Test
        void 없는_파일이면_404를_반환한다() throws Exception {
            // given
            String token = login("sub-stacked-404");

            // when & then
            mockMvc.perform(post("/api/reviews/stacked-generate-preview")
                            .header("Authorization", "Bearer " + token)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"fileId\": \"ghost-file\", \"summaryModelId\": \"m\"}"))
                    .andExpect(status().isNotFound());
        }

        @Test
        void 소유자가_아니면_403을_반환한다() throws Exception {
            // given
            String ownerToken = login("sub-stacked-owner");
            String strangerToken = login("sub-stacked-stranger");
            String fileId = seedMarkdown(subjectOf(ownerToken), "# A\nbody");

            // when & then
            mockMvc.perform(post("/api/reviews/stacked-generate-preview")
                            .header("Authorization", "Bearer " + strangerToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                    {"fileId": "%s", "summaryModelId": "m"}
                                    """.formatted(fileId)))
                    .andExpect(status().isForbidden());
        }

        @Test
        void 마크다운이_아닌_파일이면_400을_반환한다() throws Exception {
            // given
            String token = login("sub-stacked-pdf");
            String memberId = subjectOf(token);
            Content pdf = contentRepository.save(Content.create(
                    UUID.randomUUID().toString(), memberId, "노트.pdf", FileType.PDF, 42L,
                    "https://test-bucket.s3.us-east-1.amazonaws.com/member/" + memberId + "/x.pdf"));

            // when & then
            mockMvc.perform(post("/api/reviews/stacked-generate-preview")
                            .header("Authorization", "Bearer " + token)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                    {"fileId": "%s", "summaryModelId": "m"}
                                    """.formatted(pdf.getId())))
                    .andExpect(status().isBadRequest());
        }
    }
}
