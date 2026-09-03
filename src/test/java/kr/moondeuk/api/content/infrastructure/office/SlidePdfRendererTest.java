package kr.moondeuk.api.content.infrastructure.office;

import kr.moondeuk.api.content.domain.FileType;
import kr.moondeuk.api.content.exception.SourceConversionException;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDResources;
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject;
import org.apache.poi.hslf.usermodel.HSLFSlideShow;
import org.apache.poi.sl.usermodel.SlideShow;
import org.apache.poi.xslf.usermodel.XMLSlideShow;
import org.apache.poi.xslf.usermodel.XSLFSlide;
import org.apache.poi.xslf.usermodel.XSLFTextBox;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

class SlidePdfRendererTest {

    static final int LONG_EDGE = 1280;
    static final float JPEG_QUALITY = 0.8f;

    private final SlidePdfRenderer renderer = new SlidePdfRenderer(LONG_EDGE, JPEG_QUALITY);

    @Nested
    class pptx {

        @Test
        void 슬라이드마다_한_페이지짜리_PDF를_만든다() {
            // given
            byte[] pptx = pptxWithSlides("첫 장", "둘째 장", "셋째 장");

            // when
            SlidePdfRenderer.RenderedPdf result = renderer.render(FileType.PPTX, pptx);

            // then
            assertThat(result.pageCount()).isEqualTo(3);
            assertThat(pageCountOf(result.bytes())).isEqualTo(3);
        }

        @Test
        void 페이지_비율은_슬라이드_비율을_따르고_이미지_장변은_규격_픽셀이다() {
            // given: XMLSlideShow 기본 슬라이드 크기 720×540(4:3)
            byte[] pptx = pptxWithSlides("본문");

            // when
            SlidePdfRenderer.RenderedPdf result = renderer.render(FileType.PPTX, pptx);

            // then
            PDImageXObject image;
            try (PDDocument doc = Loader.loadPDF(result.bytes())) {
                PDPage page = doc.getPage(0);
                assertThat(page.getMediaBox().getWidth() / page.getMediaBox().getHeight())
                        .isCloseTo(720f / 540f, within(0.01f));
                image = firstImage(page);
                assertThat(Math.max(image.getWidth(), image.getHeight())).isEqualTo(LONG_EDGE);
                assertThat((double) image.getWidth() / image.getHeight()).isCloseTo(720.0 / 540.0, within(0.01));
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }

        @Test
        void 한글_텍스트가_글자로_그려진다() {
            // given: 슬라이드 폰트("맑은 고딕")가 없는 환경(CI)에서도 번들 폰트로 폴백되어 빈 화면이 아니어야 한다
            byte[] pptx = pptxWithSlides("에빙하우스 망각 곡선");

            // when
            SlidePdfRenderer.RenderedPdf result = renderer.render(FileType.PPTX, pptx);

            // then
            assertThat(darkPixelCount(result.bytes())).isGreaterThan(200);
        }

        @Test
        void 슬라이드가_없으면_SourceConversionException을_던진다() {
            // given
            byte[] pptx = pptxWithSlides();

            // when & then
            assertThatThrownBy(() -> renderer.render(FileType.PPTX, pptx))
                    .isInstanceOf(SourceConversionException.class);
        }

        @Test
        void pptx가_아닌_바이트는_SourceConversionException을_던진다() {
            // when & then
            assertThatThrownBy(() -> renderer.render(FileType.PPTX, new byte[]{1, 2, 3}))
                    .isInstanceOf(SourceConversionException.class);
        }
    }

    @Nested
    class ppt {

        @Test
        void 구형_바이너리_슬라이드도_페이지로_만든다() {
            // given
            byte[] ppt = pptWithSlides("legacy one", "legacy two");

            // when
            SlidePdfRenderer.RenderedPdf result = renderer.render(FileType.PPT, ppt);

            // then
            assertThat(result.pageCount()).isEqualTo(2);
            assertThat(pageCountOf(result.bytes())).isEqualTo(2);
        }

        @Test
        void pptx_바이트를_ppt로_읽으면_SourceConversionException을_던진다() {
            // given: 확장자와 실제 형식이 다른 파일
            byte[] pptx = pptxWithSlides("본문");

            // when & then
            assertThatThrownBy(() -> renderer.render(FileType.PPT, pptx))
                    .isInstanceOf(SourceConversionException.class);
        }
    }

    @Test
    void 슬라이드_형식이_아닌_FileType은_IllegalArgumentException이다() {
        // when & then
        assertThatThrownBy(() -> renderer.render(FileType.PDF, new byte[0]))
                .isInstanceOf(IllegalArgumentException.class);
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

    private static PDImageXObject firstImage(PDPage page) throws IOException {
        PDResources resources = page.getResources();
        List<PDImageXObject> images = new ArrayList<>();
        for (var name : resources.getXObjectNames()) {
            if (resources.getXObject(name) instanceof PDImageXObject image) {
                images.add(image);
            }
        }
        assertThat(images).hasSize(1);
        return images.get(0);
    }

    // 첫 페이지 이미지에서 어두운 픽셀 수 — 글자가 그려졌는지의 근사 지표(빈 흰 화면이면 0에 가깝다)
    private static int darkPixelCount(byte[] pdf) {
        try (PDDocument doc = Loader.loadPDF(pdf)) {
            BufferedImage image = firstImage(doc.getPage(0)).getImage();
            int dark = 0;
            for (int y = 0; y < image.getHeight(); y += 2) {
                for (int x = 0; x < image.getWidth(); x += 2) {
                    int rgb = image.getRGB(x, y);
                    int luminance = ((rgb >> 16) & 0xFF) + ((rgb >> 8) & 0xFF) + (rgb & 0xFF);
                    if (luminance < 3 * 100) dark++;
                }
            }
            return dark;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
