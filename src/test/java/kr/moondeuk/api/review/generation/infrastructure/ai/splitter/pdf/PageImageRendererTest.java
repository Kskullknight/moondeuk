package kr.moondeuk.api.review.generation.infrastructure.ai.splitter.pdf;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.List;
import java.util.Map;

import javax.imageio.ImageIO;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.junit.jupiter.api.Test;

import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.pdf.PageImageRenderer.PageImage;

class PageImageRendererTest {

    private final PageImageRenderer renderer = new PageImageRenderer();

    // 가로 200×100pt 페이지, 왼쪽 위 사분면(100×50)만 검게 칠한다 — 회전 후 검은 칸의 위치로 방향을 확인한다
    private static PDDocument pdf(int pages, int rotate) throws IOException {
        PDDocument document = new PDDocument();
        for (int i = 0; i < pages; i++) {
            PDPage page = new PDPage(new PDRectangle(200, 100));
            page.setRotation(rotate);
            document.addPage(page);
            try (PDPageContentStream content = new PDPageContentStream(document, page)) {
                content.addRect(0, 50, 100, 50);
                content.fill();
            }
        }
        return document;
    }

    private static BufferedImage decode(byte[] jpeg) throws IOException {
        return ImageIO.read(new ByteArrayInputStream(jpeg));
    }

    private static boolean dark(BufferedImage image, double fx, double fy) {
        int rgb = image.getRGB((int) (image.getWidth() * fx), (int) (image.getHeight() * fy));
        return (rgb & 0xff) < 64;
    }

    @Test
    void 장변_px_로_렌더하고_시계방향으로_돌린_4장을_만든다() throws IOException {
        // when
        PageImage page;
        try (PDDocument document = pdf(1, 0)) {
            page = renderer.render(document, 1, 1, 200).get(0);
        }
        Map<Integer, byte[]> rotations = PageImageRenderer.rotations(page.jpeg());

        // then
        assertThat(page.width()).isEqualTo(200);
        assertThat(page.height()).isEqualTo(100);
        assertThat(page.pdfRotate()).isZero();
        assertThat(rotations).containsOnlyKeys(0, 90, 180, 270);
        assertThat(rotations.get(0)).isSameAs(page.jpeg());

        BufferedImage upright = decode(rotations.get(0));
        assertThat(dark(upright, 0.25, 0.25)).isTrue();
        assertThat(dark(upright, 0.75, 0.75)).isFalse();

        // 시계 90 — 세로로 바뀌고 검은 칸이 오른쪽 위로
        BufferedImage cw90 = decode(rotations.get(90));
        assertThat(cw90.getWidth()).isEqualTo(100);
        assertThat(cw90.getHeight()).isEqualTo(200);
        assertThat(dark(cw90, 0.75, 0.25)).isTrue();
        assertThat(dark(cw90, 0.25, 0.25)).isFalse();

        // 180 — 오른쪽 아래, 270 — 왼쪽 아래
        assertThat(dark(decode(rotations.get(180)), 0.75, 0.75)).isTrue();
        assertThat(dark(decode(rotations.get(270)), 0.25, 0.75)).isTrue();

        BufferedImage preview = decode(PageImageRenderer.preview(page.jpeg(), 50));
        assertThat(Math.max(preview.getWidth(), preview.getHeight())).isEqualTo(50);
    }

    @Test
    void PDF_Rotate_는_렌더에_반영되고_장변은_그대로다() throws IOException {
        // when — /Rotate 90 은 뷰어처럼 시계 90 으로 보인다
        PageImage page;
        try (PDDocument document = pdf(1, 90)) {
            page = renderer.render(document, 1, 1, 200).get(0);
        }

        // then
        assertThat(page.pdfRotate()).isEqualTo(90);
        assertThat(page.width()).isEqualTo(100);
        assertThat(page.height()).isEqualTo(200);
        assertThat(dark(decode(page.jpeg()), 0.75, 0.25)).isTrue();
    }

    @Test
    void 끝_쪽이_문서를_넘으면_문서_끝까지_시작_쪽이_넘으면_예외() throws IOException {
        try (PDDocument document = pdf(3, 0)) {
            List<PageImage> pages = renderer.render(document, 2, 10, 100);
            assertThat(pages).extracting(PageImage::page).containsExactly(2, 3);

            assertThatThrownBy(() -> renderer.render(document, 4, 5, 100))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("문서 쪽수 3");
        }
    }
}
