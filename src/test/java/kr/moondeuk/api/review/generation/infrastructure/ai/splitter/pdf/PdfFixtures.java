package kr.moondeuk.api.review.generation.infrastructure.ai.splitter.pdf;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;

// PDF 분할 테스트 픽스처 — 바이너리 PDF를 리포에 넣지 않고 테스트 안에서 생성한다.
// 표준 14 폰트(Helvetica)는 한글을 인코딩하지 못하므로 픽스처 텍스트는 ASCII 한 줄로 제한한다.
public final class PdfFixtures {

    private PdfFixtures() {
    }

    // 페이지당 한 줄 텍스트로 PDF를 만든다. 빈 문자열이면 텍스트 없는 페이지(스캔본 흉내).
    public static PDDocument documentWithPages(String... pageTexts) {
        try {
            PDDocument document = new PDDocument();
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
            return document;
        } catch (IOException e) {
            throw new UncheckedIOException("테스트 PDF 생성 실패", e);
        }
    }

    static byte[] toBytes(PDDocument document) {
        try (ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            document.save(out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new UncheckedIOException("테스트 PDF 직렬화 실패", e);
        }
    }
}
