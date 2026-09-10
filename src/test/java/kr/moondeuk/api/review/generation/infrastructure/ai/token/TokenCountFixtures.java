package kr.moondeuk.api.review.generation.infrastructure.ai.token;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.encryption.AccessPermission;
import org.apache.pdfbox.pdmodel.encryption.StandardProtectionPolicy;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.apache.poi.xwpf.usermodel.XWPFDocument;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;

// 토큰 계산 테스트 픽스처 — 바이너리를 리포에 넣지 않고 테스트 안에서 생성한다.
// 표준 14 폰트(Helvetica)는 한글을 인코딩하지 못하므로 PDF 픽스처 텍스트는 ASCII로 제한한다.
final class TokenCountFixtures {

    private TokenCountFixtures() {
    }

    // 페이지당 한 줄 텍스트 PDF. 빈 문자열이면 텍스트 없는 페이지(스캔본 흉내).
    static byte[] pdfWithPages(String... pageTexts) {
        try (PDDocument document = new PDDocument()) {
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
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            document.save(out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new UncheckedIOException("테스트 PDF 생성 실패", e);
        }
    }

    // 소유자 비밀번호만 걸린 PDF(사용자 비밀번호 "") — 뷰어에서 그냥 열리지만 isEncrypted()는 true.
    // 인쇄·복사 제한(권한)을 켜 둔다: PDFTextStripper는 권한을 검사하지 않으므로 추출이 되어야 한다.
    static byte[] ownerPasswordPdfWithPages(String... pageTexts) {
        AccessPermission permission = new AccessPermission();
        permission.setCanPrint(false);
        permission.setCanExtractContent(false);
        permission.setCanModify(false);
        return protect(pdfWithPages(pageTexts), "owner", "", permission);
    }

    // 사용자 비밀번호가 걸린 PDF — 비밀번호 없이는 열리지 않는다(InvalidPasswordException).
    static byte[] userPasswordPdfWithPages(String... pageTexts) {
        return protect(pdfWithPages(pageTexts), "owner", "user", new AccessPermission());
    }

    private static byte[] protect(byte[] plain, String ownerPassword, String userPassword,
                                  AccessPermission permission) {
        try (PDDocument document = Loader.loadPDF(plain)) {
            StandardProtectionPolicy policy = new StandardProtectionPolicy(ownerPassword, userPassword, permission);
            policy.setEncryptionKeyLength(256);
            policy.setPreferAES(true);
            document.protect(policy);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            document.save(out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new UncheckedIOException("테스트 암호화 PDF 생성 실패", e);
        }
    }

    // 문단 하나당 텍스트 하나인 docx. 추출 텍스트는 문단마다 개행이 붙는다("a\nb\n").
    static byte[] docxWithParagraphs(String... paragraphs) {
        try (XWPFDocument document = new XWPFDocument()) {
            for (String paragraph : paragraphs) {
                document.createParagraph().createRun().setText(paragraph);
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            document.write(out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new UncheckedIOException("테스트 docx 생성 실패", e);
        }
    }

    // POI는 구형 .doc를 새로 만들지 못하므로 textutil로 만든 Word 97 픽스처를 읽는다.
    static byte[] sampleDoc() {
        try (InputStream in = TokenCountFixtures.class.getClassLoader().getResourceAsStream("fixtures/sample.doc")) {
            if (in == null) {
                throw new IllegalStateException("픽스처 없음: fixtures/sample.doc");
            }
            return in.readAllBytes();
        } catch (IOException e) {
            throw new UncheckedIOException("픽스처 로드 실패", e);
        }
    }

    static byte[] pngBytes(int width, int height) {
        try {
            BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            ImageIO.write(image, "png", out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new UncheckedIOException("테스트 PNG 생성 실패", e);
        }
    }
}
