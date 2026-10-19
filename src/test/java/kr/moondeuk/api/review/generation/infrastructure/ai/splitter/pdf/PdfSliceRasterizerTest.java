package kr.moondeuk.api.review.generation.infrastructure.ai.splitter.pdf;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.graphics.PDXObject;
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

class PdfSliceRasterizerTest {

    // 픽스처 페이지는 Letter(612×792pt) — 장변은 792pt. 장변 상한 px 에 맞춘 배율로 폭이 정해진다(PDFBox 는 float 배율을 버림하므로 ±1)
    private static final int LETTER_WIDTH_PT = 612;
    private static final int LETTER_HEIGHT_PT = 792;
    private static final int LONG_EDGE = 1754;
    private static final int FALLBACK_LONG_EDGE = 1169;

    private static int expectedWidthPx(int longEdgePx) {
        return Math.round(LETTER_WIDTH_PT * ((float) longEdgePx / LETTER_HEIGHT_PT));
    }

    private static List<PDImageXObject> imagesOf(byte[] pdfBytes) throws IOException {
        List<PDImageXObject> images = new ArrayList<>();
        try (PDDocument document = Loader.loadPDF(pdfBytes)) {
            for (PDPage page : document.getPages()) {
                for (COSName name : page.getResources().getXObjectNames()) {
                    PDXObject xObject = page.getResources().getXObject(name);
                    if (xObject instanceof PDImageXObject image) {
                        images.add(image);
                    }
                }
            }
        }
        return images;
    }

    @Test
    void 페이지를_지정_DPI_JPEG로_다시_그려_예산_안으로_줄인다() throws IOException {
        // given — 노이즈 이미지 2 페이지는 무손실로 수 MB, 장변 1754px JPEG 로는 그보다 훨씬 작다
        try (PDDocument source = PdfFixtures.documentWithImagePages(2, 1000, 1400)) {
            long originalBytes = PdfFixtures.toBytes(source).length;
            PdfSliceRasterizer rasterizer = new PdfSliceRasterizer(LONG_EDGE, FALLBACK_LONG_EDGE, 0.7f);

            // when
            byte[] result = rasterizer.rasterize(source, 0, 1, originalBytes);

            // then — 페이지 수·크기 유지, 이미지는 장변 상한에 맞춘 폭, 결과는 원본보다 작다
            assertThat(result.length).isLessThan((int) originalBytes);
            try (PDDocument document = Loader.loadPDF(result)) {
                assertThat(document.getNumberOfPages()).isEqualTo(2);
                assertThat(document.getPage(0).getMediaBox().getWidth()).isEqualTo(LETTER_WIDTH_PT);
            }
            List<PDImageXObject> images = imagesOf(result);
            assertThat(images).hasSize(2);
            assertThat(images.get(0).getWidth()).isCloseTo(expectedWidthPx(LONG_EDGE), within(1));
            assertThat(images.get(0).getHeight()).isCloseTo(LONG_EDGE, within(1));
            assertThat(images.get(0).getSuffix()).isEqualTo("jpg");
        }
    }

    @Test
    void 첫_상한으로_예산을_넘으면_폴백_상한으로_한_번_더_시도한다() throws IOException {
        try (PDDocument source = PdfFixtures.documentWithImagePages(1, 1000, 1400)) {
            // given — 폴백(1169px) 결과 크기를 먼저 재서, 그보다 조금 큰 예산을 건다 (1754px 는 넘고 1169px 는 통과)
            long fallbackSize = new PdfSliceRasterizer(FALLBACK_LONG_EDGE, FALLBACK_LONG_EDGE, 0.7f).rasterize(source, 0, 0, Long.MAX_VALUE).length;
            long budget = fallbackSize + 1024;

            // when
            byte[] result = new PdfSliceRasterizer(LONG_EDGE, FALLBACK_LONG_EDGE, 0.7f).rasterize(source, 0, 0, budget);

            // then
            assertThat(result.length).isLessThanOrEqualTo((int) budget);
            assertThat(imagesOf(result).get(0).getWidth()).isCloseTo(expectedWidthPx(FALLBACK_LONG_EDGE), within(1));
        }
    }

    @Test
    void 폴백으로도_예산을_넘으면_마지막_결과를_그대로_돌려준다() throws IOException {
        try (PDDocument source = PdfFixtures.documentWithImagePages(1, 1000, 1400)) {
            // when — 예산 1바이트: 어떤 상한으로도 지킬 수 없지만 예외 없이 폴백 결과를 준다(최종 판정은 호출자 몫)
            byte[] result = new PdfSliceRasterizer(LONG_EDGE, FALLBACK_LONG_EDGE, 0.7f).rasterize(source, 0, 0, 1L);

            // then
            assertThat(result.length).isGreaterThan(1);
            assertThat(imagesOf(result).get(0).getWidth()).isCloseTo(expectedWidthPx(FALLBACK_LONG_EDGE), within(1));
        }
    }

    @Test
    void 페이지가_픽셀_크기인_스캔은_장변_상한으로_축소하고_확대하지_않는다() throws IOException {
        // given — iOS 스캔처럼 2176×3382px 이미지를 2176×3382pt 페이지에 넣은 문서 (DPI 기준이면 150 DPI 가 2배 확대가 된다)
        PDRectangle scanPage = new PDRectangle(2176, 3382);
        try (PDDocument source = PdfFixtures.documentWithImagePages(1, 1088, 1691, scanPage)) {

            // when
            byte[] result = new PdfSliceRasterizer(LONG_EDGE, FALLBACK_LONG_EDGE, 0.7f)
                    .rasterize(source, 0, 0, Long.MAX_VALUE);

            // then — 장변 3382pt → 1754px, 폭은 비례(1128px). 페이지 크기는 원본 pt 그대로
            PDImageXObject image = imagesOf(result).get(0);
            assertThat(image.getHeight()).isCloseTo(LONG_EDGE, within(1));
            assertThat(image.getWidth()).isCloseTo(Math.round(2176 * (LONG_EDGE / 3382f)), within(1));
            try (PDDocument document = Loader.loadPDF(result)) {
                assertThat(document.getPage(0).getMediaBox().getHeight()).isEqualTo(3382);
            }
        }
    }

    @Test
    void 페이지_범위만_렌더한다() throws IOException {
        try (PDDocument source = PdfFixtures.documentWithImagePages(3, 200, 200)) {
            byte[] result = new PdfSliceRasterizer(400, 400, 0.7f).rasterize(source, 1, 2, Long.MAX_VALUE);

            try (PDDocument document = Loader.loadPDF(result)) {
                assertThat(document.getNumberOfPages()).isEqualTo(2);
            }
        }
    }

    @Test
    void Rotate_90_쪽은_보이는_방향의_세로_쪽으로_다시_그려_비율을_지킨다() throws IOException {
        // given — 가로 MediaBox(400×200pt)에 /Rotate 90 → 뷰어에는 세로 200×400. 왼쪽 위(PDF 좌표) 사분면만 검게 칠해
        // 뷰어 기준 오른쪽 위에 검은 칸이 보인다 (DEV-629: 예전엔 세로 렌더를 가로 MediaBox 에 채워 2배로 찌그러뜨렸다)
        byte[] bytes;
        try (PDDocument document = new PDDocument()) {
            PDPage page = new PDPage(new PDRectangle(400, 200));
            page.setRotation(90);
            document.addPage(page);
            try (org.apache.pdfbox.pdmodel.PDPageContentStream content =
                         new org.apache.pdfbox.pdmodel.PDPageContentStream(document, page)) {
                content.addRect(0, 100, 200, 100);
                content.fill();
            }
            bytes = PdfFixtures.toBytes(document);
        }

        // when
        byte[] result;
        try (PDDocument source = Loader.loadPDF(bytes)) {
            result = new PdfSliceRasterizer(400, 400, 0.9f).rasterize(source, 0, 0, Long.MAX_VALUE);
        }

        // then — 결과 쪽은 /Rotate 없이 세로 200×400pt, 렌더하면 세로 이미지에 검은 칸이 오른쪽 위에만
        try (PDDocument document = Loader.loadPDF(result)) {
            PDPage page = document.getPage(0);
            assertThat(page.getRotation()).isZero();
            assertThat(page.getMediaBox().getWidth()).isCloseTo(200f, within(0.5f));
            assertThat(page.getMediaBox().getHeight()).isCloseTo(400f, within(0.5f));
            java.awt.image.BufferedImage image = new org.apache.pdfbox.rendering.PDFRenderer(document).renderImage(0, 1f);
            assertThat(image.getHeight()).isGreaterThan(image.getWidth());
            assertThat(dark(image, 0.75, 0.25)).isTrue();
            assertThat(dark(image, 0.25, 0.25)).isFalse();
            assertThat(dark(image, 0.75, 0.75)).isFalse();
        }
    }

    private static boolean dark(java.awt.image.BufferedImage image, double fx, double fy) {
        return (image.getRGB((int) (image.getWidth() * fx), (int) (image.getHeight() * fy)) & 0xff) < 64;
    }

    @Test
    void 잘못된_설정은_기동_실패한다() {
        assertThatThrownBy(() -> new PdfSliceRasterizer(0, 0, 0.7f)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new PdfSliceRasterizer(1754, 2000, 0.7f)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new PdfSliceRasterizer(1754, 1169, 0f)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new PdfSliceRasterizer(1754, 1169, 1.5f)).isInstanceOf(IllegalArgumentException.class);
    }
}
