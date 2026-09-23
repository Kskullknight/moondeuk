package kr.moondeuk.api.review.generation.infrastructure.ai.splitter.pdf;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.apache.pdfbox.pdmodel.graphics.image.LosslessFactory;
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.Random;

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

    // 페이지마다 랜덤 노이즈 이미지를 무손실로 넣은 PDF — 스캔본처럼 페이지당 수 MB 가 되어 바이트 예산을 넘긴다.
    // 노이즈는 Flate 로도 JPEG 로도 잘 안 줄어드니 크기 관련 검증이 안정적이다. 텍스트 레이어는 없다.
    public static PDDocument documentWithImagePages(int pageCount, int widthPx, int heightPx) {
        return documentWithImagePages(pageCount, widthPx, heightPx, PDRectangle.LETTER);
    }

    // 페이지 크기를 지정하는 변형 — iOS 스캔처럼 1px=1pt 로 페이지가 수천 pt 인 문서를 흉내 낼 때 쓴다
    public static PDDocument documentWithImagePages(int pageCount, int widthPx, int heightPx, PDRectangle pageSize) {
        try {
            PDDocument document = new PDDocument();
            Random random = new Random(42);
            for (int i = 0; i < pageCount; i++) {
                BufferedImage image = new BufferedImage(widthPx, heightPx, BufferedImage.TYPE_INT_RGB);
                for (int y = 0; y < heightPx; y++) {
                    for (int x = 0; x < widthPx; x++) {
                        image.setRGB(x, y, random.nextInt(0x1000000));
                    }
                }
                PDPage page = new PDPage(pageSize);
                document.addPage(page);
                PDImageXObject xObject = LosslessFactory.createFromImage(document, image);
                try (PDPageContentStream contentStream = new PDPageContentStream(document, page)) {
                    contentStream.drawImage(xObject, 0, 0, page.getMediaBox().getWidth(),
                            page.getMediaBox().getHeight());
                }
            }
            return document;
        } catch (IOException e) {
            throw new UncheckedIOException("테스트 이미지 PDF 생성 실패", e);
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
