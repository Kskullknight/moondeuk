package kr.moondeuk.api.review.generation.infrastructure.ai.splitter.pdf;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.util.Map;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.apache.pdfbox.pdmodel.graphics.state.RenderingMode;
import org.apache.pdfbox.util.Matrix;
import org.junit.jupiter.api.Test;

// DEV-701: 글자 레이어로 쪽 방향 정하기 — 보이는 글자가 충분하고 한 방향이 대부분인 쪽은 렌더·LLM 없이 시계 보정각을 낸다.
// 보이는 영역 밖 글자(인쇄 슬러그)와 투명 글자(스캔 OCR 레이어)는 세지 않는다 — OCR 쪽은 이미지 판정 몫이다.
class TextLayerOrientationTest {

    private static final String LINE = "The quick brown fox jumps over the lazy dog";

    // 본문을 사용자 공간 반시계 ccw 도로 rows 줄 쓴다. 줄마다 공백 뺀 35자
    private static void write(PDDocument document, PDPage page, int ccw, int rows, float x, float y,
                              RenderingMode mode) throws IOException {
        try (PDPageContentStream content = new PDPageContentStream(document, page,
                PDPageContentStream.AppendMode.APPEND, false)) {
            for (int row = 0; row < rows; row++) {
                double radians = Math.toRadians(ccw);
                float offset = 14f * row;
                float rowX = x + (float) (Math.sin(radians) * offset);
                float rowY = y - (float) (Math.cos(radians) * offset);
                content.beginText();
                content.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 10);
                content.setRenderingMode(mode);
                content.setTextMatrix(Matrix.getRotateInstance(radians, rowX, rowY));
                content.showText(LINE);
                content.endText();
            }
        }
    }

    private static PDPage page(PDDocument document) {
        PDPage page = new PDPage(PDRectangle.A4);
        document.addPage(page);
        return page;
    }

    @Test
    void 보이는_글자가_충분한_정방향_쪽은_보정각_0이다() throws IOException {
        try (PDDocument document = new PDDocument()) {
            write(document, page(document), 0, 3, 50, 700, RenderingMode.FILL);

            assertThat(TextLayerOrientation.read(document)).containsExactly(Map.entry(1, 0));
        }
    }

    @Test
    void 본문이_누워_쓰인_쪽은_글자_방향으로_시계_보정각을_낸다() throws IOException {
        // 반시계 90 으로 쓰인 본문(아래→위로 읽힘)은 시계 90 을 더하면 바로 선다. 180·270 도 같은 규칙
        try (PDDocument document = new PDDocument()) {
            write(document, page(document), 90, 3, 300, 100, RenderingMode.FILL);
            write(document, page(document), 180, 3, 500, 300, RenderingMode.FILL);
            write(document, page(document), 270, 3, 300, 700, RenderingMode.FILL);

            assertThat(TextLayerOrientation.read(document)).containsExactly(
                    Map.entry(1, 90), Map.entry(2, 180), Map.entry(3, 270));
        }
    }

    @Test
    void Rotate_가_걸린_쪽은_뷰어에_보이는_방향_기준으로_보정각을_낸다() throws IOException {
        // 본문은 정상인데 /Rotate 90 으로 시계 방향으로 누워 보인다 — 시계 270 을 더해야(/Rotate 0) 바로 선다
        try (PDDocument document = new PDDocument()) {
            PDPage page = page(document);
            write(document, page, 0, 3, 50, 700, RenderingMode.FILL);
            page.setRotation(90);

            assertThat(TextLayerOrientation.read(document)).containsExactly(Map.entry(1, 270));
        }
    }

    @Test
    void 낸_보정각을_적용하면_정방향이_된다() throws IOException {
        try (PDDocument document = new PDDocument()) {
            write(document, page(document), 90, 3, 300, 100, RenderingMode.FILL);
            PDPage turned = page(document);
            write(document, turned, 0, 3, 50, 700, RenderingMode.FILL);
            turned.setRotation(270);

            new PdfPageRotator().apply(document, TextLayerOrientation.read(document));

            assertThat(TextLayerOrientation.read(document)).containsExactly(Map.entry(1, 0), Map.entry(2, 0));
        }
    }

    @Test
    void 보이는_영역_밖_글자는_세지_않는다() throws IOException {
        // 인쇄 슬러그(재단선 밖 작업 표기)는 본문과 다른 방향으로 많이 들어 있다 — CropBox 안 본문만 본다
        try (PDDocument document = new PDDocument()) {
            PDPage page = page(document);
            write(document, page, 0, 3, 80, 700, RenderingMode.FILL);
            write(document, page, 270, 12, 40, 500, RenderingMode.FILL);
            page.setCropBox(new PDRectangle(60, 60, 475, 722));

            assertThat(TextLayerOrientation.read(document)).containsExactly(Map.entry(1, 0));
        }
    }

    @Test
    void 글자가_적거나_투명_글자뿐인_쪽은_정하지_않는다() throws IOException {
        // 투명 글자 = 스캔 OCR 레이어. 회전된 스캔에 엔진이 정방향으로 글자를 얹을 수 있어 이미지 판정에 맡긴다
        try (PDDocument document = new PDDocument()) {
            page(document);
            write(document, page(document), 0, 1, 50, 700, RenderingMode.FILL);
            write(document, page(document), 0, 5, 50, 700, RenderingMode.NEITHER);

            assertThat(TextLayerOrientation.read(document)).isEmpty();
        }
    }

    @Test
    void 방향이_섞여_한_방향이_대부분이_아니면_정하지_않는다() throws IOException {
        try (PDDocument document = new PDDocument()) {
            PDPage page = page(document);
            write(document, page, 0, 3, 50, 700, RenderingMode.FILL);
            write(document, page, 90, 3, 400, 100, RenderingMode.FILL);

            assertThat(TextLayerOrientation.read(document)).isEmpty();
        }
    }
}
