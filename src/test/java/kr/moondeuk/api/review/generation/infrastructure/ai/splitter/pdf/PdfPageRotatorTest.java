package kr.moondeuk.api.review.generation.infrastructure.ai.splitter.pdf;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Map;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.junit.jupiter.api.Test;

class PdfPageRotatorTest {

    private final PdfPageRotator rotator = new PdfPageRotator();

    private static byte[] pdf(int... rotations) throws IOException {
        try (PDDocument document = new PDDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            for (int rotation : rotations) {
                PDPage page = new PDPage();
                page.setRotation(rotation);
                document.addPage(page);
            }
            document.save(out);
            return out.toByteArray();
        }
    }

    @Test
    void 지정한_쪽만_기존_Rotate_에_시계_각도를_더한다() throws IOException {
        // when — 1쪽 +90, 3쪽(/Rotate 270) +90 → 0, 2쪽은 그대로
        byte[] rotated = rotator.rotate(pdf(0, 0, 270), Map.of(1, 90, 3, 90));

        // then
        try (PDDocument document = Loader.loadPDF(rotated)) {
            assertThat(document.getNumberOfPages()).isEqualTo(3);
            assertThat(document.getPage(0).getRotation()).isEqualTo(90);
            assertThat(document.getPage(1).getRotation()).isZero();
            assertThat(document.getPage(2).getRotation()).isZero();
        }
    }

    @Test
    void 열린_문서에_바로_적용하고_빈_맵이면_그대로다() throws IOException {
        try (PDDocument document = Loader.loadPDF(pdf(0, 90))) {
            rotator.apply(document, Map.of(2, 180));
            rotator.apply(document, Map.of());

            assertThat(document.getPage(0).getRotation()).isZero();
            assertThat(document.getPage(1).getRotation()).isEqualTo(270);
        }
    }

    @Test
    void 없는_쪽은_거부한다() {
        assertThatThrownBy(() -> rotator.rotate(pdf(0), Map.of(2, 90)))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
