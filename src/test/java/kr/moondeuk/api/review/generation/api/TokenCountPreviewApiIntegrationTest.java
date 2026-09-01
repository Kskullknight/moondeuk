package kr.moondeuk.api.review.generation.api;

import com.knuddels.jtokkit.Encodings;
import com.knuddels.jtokkit.api.Encoding;
import com.knuddels.jtokkit.api.EncodingType;
import kr.moondeuk.api.content.domain.Content;
import kr.moondeuk.api.content.domain.FileType;
import kr.moondeuk.api.content.domain.ImageType;
import kr.moondeuk.api.content.domain.NotionImage;
import kr.moondeuk.api.content.repository.ContentRepository;
import kr.moondeuk.api.content.repository.NotionImageRepository;
import kr.moondeuk.api.support.AbstractApiIntegrationTest;
import kr.moondeuk.api.support.FakeS3ContentReader;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.apache.pdfbox.text.PDFTextStripper;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

// 실 Bedrock 호출 금지 — 테스트 설정은 app.ai.token-counter.provider=local(JTokkit)이라
// 토큰 수가 결정적이다. S3는 FakeS3ContentReader를 쓴다.
class TokenCountPreviewApiIntegrationTest extends AbstractApiIntegrationTest {

    // 테스트 리소스 application.properties의 app.ai.bedrock.sdk.model-id 값
    private static final String DEFAULT_MODEL = "us.anthropic.claude-sonnet-4-5-20250929-v1:0";
    private static final Encoding CL100K = Encodings.newDefaultEncodingRegistry()
            .getEncoding(EncodingType.CL100K_BASE);

    @Autowired
    ContentRepository contentRepository;

    @Autowired
    NotionImageRepository notionImageRepository;

    @Autowired
    FakeS3ContentReader s3ContentReader;

    private static int tokens(String text) {
        return CL100K.countTokensOrdinary(text);
    }

    private String seedFile(String memberId, String name, FileType fileType, byte[] bytes) {
        String url = "https://test-bucket.s3.us-east-1.amazonaws.com/member/" + memberId + "/"
                + UUID.randomUUID() + "." + (fileType == FileType.MD ? "md" : "pdf");
        s3ContentReader.register(url, bytes);
        Content content = contentRepository.save(Content.create(
                UUID.randomUUID().toString(), memberId, name, fileType, bytes.length, url));
        return content.getId();
    }

    @Nested
    class 토큰_계산_미리보기 {

        @Test
        void 마크다운_파일의_입력_토큰_수를_기본_모델로_계산한다() throws Exception {
            // given
            String token = login("sub-token-count-md");
            String markdown = "# 정리 노트\n\n한글 본문입니다.";
            String fileId = seedFile(subjectOf(token), "노트.md", FileType.MD,
                    markdown.getBytes(StandardCharsets.UTF_8));
            int expected = tokens("user") + tokens("study-material") + tokens(markdown);

            // when & then
            mockMvc.perform(post("/api/reviews/token-count-preview")
                            .header("Authorization", "Bearer " + token)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                    {"fileId": "%s"}
                                    """.formatted(fileId)))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.modelId").value(DEFAULT_MODEL))
                    .andExpect(jsonPath("$.inputTokens").value(expected))
                    .andExpect(jsonPath("$.textTokens").value(expected))
                    .andExpect(jsonPath("$.imageTokens").value(0));
        }

        @Test
        void userPrompt와_modelId를_지정하면_반영해_계산한다() throws Exception {
            // given
            String token = login("sub-token-count-prompt");
            String markdown = "# A\n본문";
            String fileId = seedFile(subjectOf(token), "노트.md", FileType.MD,
                    markdown.getBytes(StandardCharsets.UTF_8));
            String userPrompt = "퀴즈 5개 만들어줘";
            int expected = tokens("user") + tokens("study-material") + tokens(markdown) + tokens(userPrompt);

            // when & then
            mockMvc.perform(post("/api/reviews/token-count-preview")
                            .header("Authorization", "Bearer " + token)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                    {"fileId": "%s", "modelId": "other-model", "userPrompt": "%s"}
                                    """.formatted(fileId, userPrompt)))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.modelId").value("other-model"))
                    .andExpect(jsonPath("$.inputTokens").value(expected))
                    .andExpect(jsonPath("$.textTokens").value(expected))
                    .andExpect(jsonPath("$.imageTokens").value(0));
        }

        @Test
        void 노션_콘텐츠는_이미지_토큰을_함께_계산한다() throws Exception {
            // given - 50×30 PNG → ⌈50/28⌉ × ⌈30/28⌉ = 4 이미지 토큰
            String token = login("sub-token-count-notion");
            String memberId = subjectOf(token);
            String markdown = "# 노션 페이지\n본문";
            String url = "https://test-bucket.s3.us-east-1.amazonaws.com/member/" + memberId + "/notion.md";
            s3ContentReader.register(url, markdown.getBytes(StandardCharsets.UTF_8));
            Content content = contentRepository.save(Content.createFromNotion(
                    UUID.randomUUID().toString(), memberId, "노션 페이지", FileType.MD,
                    markdown.length(), url, "notion-page-1"));
            String imageUrl = "https://test-bucket.s3.us-east-1.amazonaws.com/member/" + memberId + "/img0.png";
            byte[] png = pngBytes(50, 30);
            s3ContentReader.register(imageUrl, png);
            notionImageRepository.saveAll(List.of(NotionImage.create(
                    UUID.randomUUID().toString(), content.getId(), 0, "img0-key",
                    imageUrl, ImageType.PNG, png.length, false)));
            int expectedText = tokens("user") + tokens("study-material") + tokens(markdown);

            // when & then
            mockMvc.perform(post("/api/reviews/token-count-preview")
                            .header("Authorization", "Bearer " + token)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                    {"fileId": "%s"}
                                    """.formatted(content.getId())))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.textTokens").value(expectedText))
                    .andExpect(jsonPath("$.imageTokens").value(4))
                    .andExpect(jsonPath("$.inputTokens").value(expectedText + 4));
        }

        private byte[] pngBytes(int width, int height) {
            try {
                BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                ImageIO.write(image, "png", out);
                return out.toByteArray();
            } catch (IOException e) {
                throw new UncheckedIOException("테스트 PNG 생성 실패", e);
            }
        }

        @Test
        void PDF는_페이지_이미지_토큰을_항상_합산한다() throws Exception {
            // given - Converse는 PDF 페이지를 이미지로도 과금한다(실측 ≈1,568/쪽). 서버 래스터 크기를 알 수
            // 없어 표준 티어 상한 1,568을 페이지당 추정치로 쓴다 — Letter 1쪽 = 1568 이미지 토큰
            String token = login("sub-token-count-pdf");
            byte[] pdf = pdfBytes("visual page");
            String fileId = seedFile(subjectOf(token), "visual.pdf", FileType.PDF, pdf);
            int expectedText = tokens("user") + tokens("study-material") + tokens(extractText(pdf));

            // when & then
            mockMvc.perform(post("/api/reviews/token-count-preview")
                            .header("Authorization", "Bearer " + token)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                    {"fileId": "%s"}
                                    """.formatted(fileId)))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.textTokens").value(expectedText))
                    .andExpect(jsonPath("$.imageTokens").value(1568))
                    .andExpect(jsonPath("$.inputTokens").value(expectedText + 1568));
        }

        private byte[] pdfBytes(String text) {
            try (PDDocument document = new PDDocument()) {
                PDPage page = new PDPage();
                document.addPage(page);
                try (PDPageContentStream contentStream = new PDPageContentStream(document, page)) {
                    contentStream.beginText();
                    contentStream.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 12);
                    contentStream.newLineAtOffset(50, 700);
                    contentStream.showText(text);
                    contentStream.endText();
                }
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                document.save(out);
                return out.toByteArray();
            } catch (IOException e) {
                throw new UncheckedIOException("테스트 PDF 생성 실패", e);
            }
        }

        private String extractText(byte[] pdf) {
            try (PDDocument document = Loader.loadPDF(pdf)) {
                return new PDFTextStripper().getText(document);
            } catch (IOException e) {
                throw new UncheckedIOException("기대값용 PDF 텍스트 추출 실패", e);
            }
        }

        @Test
        void fileId가_없으면_400을_반환한다() throws Exception {
            // given
            String token = login("sub-token-count-nofile");

            // when & then
            mockMvc.perform(post("/api/reviews/token-count-preview")
                            .header("Authorization", "Bearer " + token)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{}"))
                    .andExpect(status().isBadRequest());
        }

        @Test
        void 타인의_파일이면_403을_반환한다() throws Exception {
            // given
            String ownerToken = login("sub-token-count-owner");
            String fileId = seedFile(subjectOf(ownerToken), "노트.md", FileType.MD,
                    "# A".getBytes(StandardCharsets.UTF_8));
            String otherToken = login("sub-token-count-other");

            // when & then
            mockMvc.perform(post("/api/reviews/token-count-preview")
                            .header("Authorization", "Bearer " + otherToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                    {"fileId": "%s"}
                                    """.formatted(fileId)))
                    .andExpect(status().isForbidden());
        }

        @Test
        void 없는_파일이면_404를_반환한다() throws Exception {
            // given
            String token = login("sub-token-count-missing");

            // when & then
            mockMvc.perform(post("/api/reviews/token-count-preview")
                            .header("Authorization", "Bearer " + token)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                    {"fileId": "no-such-file"}
                                    """))
                    .andExpect(status().isNotFound());
        }

        @Test
        void 손상된_PDF는_400을_반환한다() throws Exception {
            // given - PDF로 등록했지만 내용이 PDF가 아님 → 로컬 계산이 INVALID_MEDIA로 실패
            String token = login("sub-token-count-broken");
            String fileId = seedFile(subjectOf(token), "broken.pdf", FileType.PDF,
                    "PDF 아님".getBytes(StandardCharsets.UTF_8));

            // when & then
            mockMvc.perform(post("/api/reviews/token-count-preview")
                            .header("Authorization", "Bearer " + token)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                    {"fileId": "%s"}
                                    """.formatted(fileId)))
                    .andExpect(status().isBadRequest());
        }
    }
}
