package kr.moondeuk.api.review.generation.api;

import kr.moondeuk.api.content.domain.Content;
import kr.moondeuk.api.content.domain.FileType;
import kr.moondeuk.api.content.repository.ContentRepository;
import kr.moondeuk.api.support.AbstractApiIntegrationTest;
import kr.moondeuk.api.support.FakePdfSliceStore;
import kr.moondeuk.api.support.FakeS3ContentReader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

// 실 S3 호출 금지 — 다운로드는 FakeS3ContentReader, 파생물 저장은 FakePdfSliceStore로 대체한다.
class PdfSplitPreviewApiIntegrationTest extends AbstractApiIntegrationTest {

    @Autowired
    ContentRepository contentRepository;

    @Autowired
    FakeS3ContentReader s3ContentReader;

    @Autowired
    FakePdfSliceStore pdfSliceStore;

    private String seedPdf(String memberId, String... pageTexts) {
        String url = "https://test-bucket.s3.us-east-1.amazonaws.com/member/" + memberId + "/"
                + UUID.randomUUID() + ".pdf";
        s3ContentReader.register(url, pdfBytes(pageTexts));
        Content content = contentRepository.save(Content.create(
                UUID.randomUUID().toString(), memberId, "문서.pdf", FileType.PDF, 42L, url));
        return content.getId();
    }

    private String seedMarkdown(String memberId) {
        String url = "https://test-bucket.s3.us-east-1.amazonaws.com/member/" + memberId + "/"
                + UUID.randomUUID() + ".md";
        s3ContentReader.register(url, "# 제목\n본문".getBytes(StandardCharsets.UTF_8));
        Content content = contentRepository.save(Content.create(
                UUID.randomUUID().toString(), memberId, "노트.md", FileType.MD, 42L, url));
        return content.getId();
    }

    private static byte[] pdfBytes(String... pageTexts) {
        try (PDDocument document = new PDDocument();
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            for (String text : pageTexts) {
                PDPage page = new PDPage();
                document.addPage(page);
                try (PDPageContentStream contentStream = new PDPageContentStream(document, page)) {
                    if (!text.isEmpty()) {
                        contentStream.beginText();
                        contentStream.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 12);
                        contentStream.newLineAtOffset(50, 700);
                        contentStream.showText(text);
                        contentStream.endText();
                    }
                }
            }
            document.save(out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new UncheckedIOException("테스트 PDF 생성 실패", e);
        }
    }

    @Nested
    class 분할_미리보기 {

        @Test
        void previewId를_발급하고_파생_PDF와_manifest를_저장한다() throws Exception {
            // given
            String token = login("sub-pdf-page");
            String memberId = subjectOf(token);
            String fileId = seedPdf(memberId, "one", "two", "three");

            // when
            String previewId = mockMvc.perform(post("/api/reviews/pdf-split-preview")
                            .header("Authorization", "Bearer " + token)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                    {"fileId": "%s", "pagesPerSlice": 2}
                                    """.formatted(fileId)))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.slices.length()").value(2))
                    .andExpect(jsonPath("$.slices[0].pageStart").value(1))
                    .andExpect(jsonPath("$.slices[0].pageEnd").value(2))
                    .andExpect(jsonPath("$.slices[0].previewText").isNotEmpty())
                    .andExpect(jsonPath("$.slices[0].textByteSize").isNumber())
                    .andExpect(jsonPath("$.slices[0].pdfByteSize").isNumber())
                    .andExpect(jsonPath("$.slices[1].pageStart").value(3))
                    .andReturn().getResponse().getContentAsString()
                    .replaceAll(".*\"previewId\":\"([^\"]+)\".*", "$1");

            // then — 파생물이 실제로 저장되었다
            String firstKey = "member/%s/chunkingfile/%s/slice-1.pdf".formatted(memberId, previewId);
            assertThat(pdfSliceStore.sliceBytes(firstKey)).isNotEmpty();
            assertThat(pdfSliceStore.manifestOf(memberId, previewId)).hasSize(2);
        }

        @Test
        void 파라미터_없이_보내면_기본_바이트_예산으로_분할한다() throws Exception {
            // given
            String token = login("sub-pdf-default");
            String fileId = seedPdf(subjectOf(token), "one", "two");

            // when & then — 기본 예산(4.5MB)이면 작은 PDF는 한 슬라이스다
            mockMvc.perform(post("/api/reviews/pdf-split-preview")
                            .header("Authorization", "Bearer " + token)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                    {"fileId": "%s"}
                                    """.formatted(fileId)))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.previewId").isNotEmpty())
                    .andExpect(jsonPath("$.slices.length()").value(1))
                    .andExpect(jsonPath("$.slices[0].pageEnd").value(2));
        }
    }

    @Nested
    class 요청_검증 {

        @Test
        void 예산과_고정_페이지_수를_동시에_보내면_400으로_거부한다() throws Exception {
            // given
            String token = login("sub-pdf-conflict");
            String fileId = seedPdf(subjectOf(token), "page");

            // when & then — 모드 충돌
            mockMvc.perform(post("/api/reviews/pdf-split-preview")
                            .header("Authorization", "Bearer " + token)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                    {"fileId": "%s", "maxSliceBytes": 1000000, "pagesPerSlice": 2}
                                    """.formatted(fileId)))
                    .andExpect(status().isBadRequest());
        }

        @Test
        void 마크다운_파일이면_400으로_거부한다() throws Exception {
            // given
            String token = login("sub-pdf-md");
            String fileId = seedMarkdown(subjectOf(token));

            // when & then
            mockMvc.perform(post("/api/reviews/pdf-split-preview")
                            .header("Authorization", "Bearer " + token)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                    {"fileId": "%s"}
                                    """.formatted(fileId)))
                    .andExpect(status().isBadRequest());
        }

        @Test
        void 타인의_파일이면_403으로_거부한다() throws Exception {
            // given
            String ownerToken = login("sub-pdf-owner");
            String fileId = seedPdf(subjectOf(ownerToken), "page");
            String otherToken = login("sub-pdf-other");

            // when & then
            mockMvc.perform(post("/api/reviews/pdf-split-preview")
                            .header("Authorization", "Bearer " + otherToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                    {"fileId": "%s"}
                                    """.formatted(fileId)))
                    .andExpect(status().isForbidden());
        }
    }
}
