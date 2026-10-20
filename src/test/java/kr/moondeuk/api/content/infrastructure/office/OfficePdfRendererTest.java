package kr.moondeuk.api.content.infrastructure.office;

import kr.moondeuk.api.content.domain.FileType;
import kr.moondeuk.api.content.exception.SourceConversionException;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.poi.hslf.usermodel.HSLFSlideShow;
import org.apache.poi.sl.usermodel.SlideShow;
import org.apache.poi.xslf.usermodel.XMLSlideShow;
import org.apache.poi.xslf.usermodel.XSLFSlide;
import org.apache.poi.xslf.usermodel.XSLFTextBox;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;

import java.awt.Rectangle;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

// 변환은 LibreOffice(soffice)에 위임하므로 이 테스트는 soffice가 설치된 환경에서만 돈다.
// CI(ubuntu 러너)와 배포 이미지에는 설치되어 있고, 로컬에 없으면 조용히 스킵된다:
//   macOS: brew install --cask libreoffice 후 soffice가 PATH에 있어야 한다.
@EnabledIf("kr.moondeuk.api.content.infrastructure.office.OfficePdfRendererTest#sofficeAvailable")
class OfficePdfRendererTest {

    private final OfficePdfRenderer renderer = new OfficePdfRenderer("soffice", 120);

    @Nested
    class pptx {

        @Test
        void 슬라이드마다_한_페이지짜리_PDF를_만든다() {
            // given
            byte[] pptx = pptxWithSlides("첫 장", "둘째 장", "셋째 장");

            // when
            OfficePdfRenderer.RenderedPdf result = renderer.render(FileType.PPTX, pptx);

            // then
            assertThat(result.pageCount()).isEqualTo(3);
            assertThat(pageCountOf(result.bytes())).isEqualTo(3);
        }

        @Test
        void 한글_텍스트가_실제_텍스트_레이어로_남는다() {
            // given: 슬라이드 글꼴이 없는 환경에서도 설치된 한글 글꼴로 대체되어 글자가 보존되어야 한다
            byte[] pptx = pptxWithSlides("에빙하우스 망각 곡선");

            // when
            OfficePdfRenderer.RenderedPdf result = renderer.render(FileType.PPTX, pptx);

            // then: POI 렌더링(이미지)과 달리 텍스트 추출이 가능하다
            assertThat(textOf(result.bytes())).contains("에빙하우스 망각 곡선");
        }

        @Test
        void pptx가_아닌_바이트는_SourceConversionException을_던진다() {
            // when & then
            assertThatThrownBy(() -> renderer.render(FileType.PPTX, new byte[]{1, 2, 3}))
                    .isInstanceOf(SourceConversionException.class);
        }
    }

    @Nested
    class 확장자_불일치 {

        @Test
        void 확장자와_실제_형식이_달라도_내용으로_판정해_변환한다() {
            // given: 실제로는 OOXML(pptx) 인데 .ppt 로 올라온 파일 — 입력 필터를 확장자로 고정하면 거절된다
            byte[] pptx = pptxWithSlides("첫 장", "둘째 장");

            // when
            OfficePdfRenderer.RenderedPdf result = renderer.render(FileType.PPT, pptx);

            // then
            assertThat(result.pageCount()).isEqualTo(2);
        }
    }

    @Nested
    class ppt {

        @Test
        void 구형_바이너리_슬라이드도_페이지로_만든다() {
            // given
            byte[] ppt = pptWithSlides("legacy one", "legacy two");

            // when
            OfficePdfRenderer.RenderedPdf result = renderer.render(FileType.PPT, ppt);

            // then
            assertThat(result.pageCount()).isEqualTo(2);
            assertThat(pageCountOf(result.bytes())).isEqualTo(2);
        }
    }

    @Nested
    class docx {

        @Test
        void 문서를_PDF로_변환하고_한글이_텍스트로_남는다() {
            // given: 단계 생성 경로가 docx 를 전사하려면 Writer 로 PDF 를 만들어야 한다
            byte[] docx = docxWithParagraphs("기억의 응고 과정", "해마는 단기 기억을 장기 기억으로 옮긴다");

            // when
            OfficePdfRenderer.RenderedPdf result = renderer.render(FileType.DOCX, docx);

            // then
            assertThat(result.pageCount()).isGreaterThanOrEqualTo(1);
            assertThat(textOf(result.bytes())).contains("기억의 응고 과정").contains("해마는 단기 기억을");
        }

        @Test
        void docx가_아닌_바이트는_SourceConversionException을_던진다() {
            // when & then
            assertThatThrownBy(() -> renderer.render(FileType.DOCX, "not a docx".getBytes()))
                    .isInstanceOf(SourceConversionException.class);
        }
    }

    @Test
    void 오피스_형식이_아닌_FileType은_IllegalArgumentException이다() {
        // when & then
        assertThatThrownBy(() -> renderer.render(FileType.PDF, new byte[0]))
                .isInstanceOf(IllegalArgumentException.class);
    }

    public static boolean sofficeAvailable() {
        try {
            Process process = new ProcessBuilder("soffice", "--version")
                    .redirectErrorStream(true).start();
            process.getInputStream().readAllBytes();
            return process.waitFor() == 0;
        } catch (IOException e) {
            return false;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    static byte[] pptxWithSlides(String... texts) {
        try (XMLSlideShow show = new XMLSlideShow()) {
            for (String text : texts) {
                XSLFSlide slide = show.createSlide();
                XSLFTextBox box = slide.createTextBox();
                box.setAnchor(new Rectangle(40, 40, 640, 200));
                box.setText(text);
            }
            return toBytes(show);
        } catch (IOException e) {
            throw new UncheckedIOException("테스트 pptx 생성 실패", e);
        }
    }

    static byte[] pptWithSlides(String... texts) {
        try (HSLFSlideShow show = new HSLFSlideShow()) {
            for (String text : texts) {
                show.createSlide().createTextBox().setText(text);
            }
            return toBytes(show);
        } catch (IOException e) {
            throw new UncheckedIOException("테스트 ppt 생성 실패", e);
        }
    }

    static byte[] docxWithParagraphs(String... texts) {
        try (XWPFDocument document = new XWPFDocument()) {
            for (String text : texts) {
                document.createParagraph().createRun().setText(text);
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            document.write(out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new UncheckedIOException("테스트 docx 생성 실패", e);
        }
    }

    private static byte[] toBytes(SlideShow<?, ?> show) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        show.write(out);
        return out.toByteArray();
    }

    private static int pageCountOf(byte[] pdf) {
        try (PDDocument doc = Loader.loadPDF(pdf)) {
            return doc.getNumberOfPages();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static String textOf(byte[] pdf) {
        try (PDDocument doc = Loader.loadPDF(pdf)) {
            return new PDFTextStripper().getText(doc);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
