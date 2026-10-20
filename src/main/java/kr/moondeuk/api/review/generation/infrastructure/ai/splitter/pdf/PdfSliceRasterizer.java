package kr.moondeuk.api.review.generation.infrastructure.ai.splitter.pdf;

import kr.moondeuk.api.review.generation.exception.PdfProcessingException;
import lombok.extern.slf4j.Slf4j;
import org.apache.pdfbox.io.IOUtils;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.graphics.image.JPEGFactory;
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject;
import org.apache.pdfbox.rendering.ImageType;
import org.apache.pdfbox.rendering.PDFRenderer;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;

// 바이트 예산을 넘는 슬라이스(고해상도 스캔본)를 페이지 단위로 작게 렌더해 JPEG 페이지 PDF 로 다시 만든다(DEV-537).
// 배율은 DPI 가 아니라 "페이지 장변을 몇 px 로 그릴지"로 정한다 — iOS 스캔 등은 1px=1pt 로 페이지가 수천 pt 라
// DPI 기준(150)은 오히려 2배 확대가 되고, 반대로 A4(842pt) 는 같은 상한(1754px)이 정확히 150 DPI 다.
// 장변 상한이 픽셀 수를 곧장 묶으므로 결과 크기가 페이지 규격과 무관하게 예측 가능하다(OfficePdfRenderer 의 long-edge-px 와 같은 방식).
// 텍스트 레이어는 사라지지만 이 슬라이스는 멀티모달 모델이 그림으로 읽으므로 결과에 영향이 없다(스캔본은 원래 텍스트가 없다).
// 첫 상한으로 예산을 넘으면 폴백 상한으로 한 번 더 시도하고, 그래도 넘으면 마지막 결과를 돌려준다 — 최종 판정은 호출자 몫.
// 쪽 크기는 원본이 뷰어에 보이는 모양 그대로 둔다 — PDFRenderer 가 /Rotate 를 반영해 렌더하므로 /Rotate 90·270 쪽은
// 가로·세로가 바뀐 이미지가 나온다. 새 쪽은 /Rotate 없이 MediaBox 의 가로·세로를 바꿔 만든다(예전엔 원본 MediaBox 에 그대로 채워
// 2배로 찌그러졌다, DEV-629). 회전 없는 쪽은 MediaBox 크기 그대로다.
@Slf4j
public class PdfSliceRasterizer {

    private final int longEdgePx;
    private final int fallbackLongEdgePx;
    private final float jpegQuality;

    public PdfSliceRasterizer(int longEdgePx, int fallbackLongEdgePx, float jpegQuality) {
        if (longEdgePx < 1 || fallbackLongEdgePx < 1 || fallbackLongEdgePx > longEdgePx
                || jpegQuality <= 0f || jpegQuality > 1f) {
            throw new IllegalArgumentException("PDF 다운샘플 설정이 잘못되었습니다: longEdgePx=" + longEdgePx
                    + ", fallbackLongEdgePx=" + fallbackLongEdgePx + " (1 이상 longEdgePx 이하), jpegQuality="
                    + jpegQuality + " (0 초과 1 이하)");
        }
        this.longEdgePx = longEdgePx;
        this.fallbackLongEdgePx = fallbackLongEdgePx;
        this.jpegQuality = jpegQuality;
    }

    public byte[] rasterize(PDDocument source, int fromIndex, int toIndex, long maxBytes) {
        byte[] result = render(source, fromIndex, toIndex, longEdgePx);
        if (result.length <= maxBytes || fallbackLongEdgePx == longEdgePx) {
            logResult(fromIndex, toIndex, longEdgePx, result.length, maxBytes);
            return result;
        }
        byte[] fallback = render(source, fromIndex, toIndex, fallbackLongEdgePx);
        logResult(fromIndex, toIndex, fallbackLongEdgePx, fallback.length, maxBytes);
        return fallback;
    }

    // 페이지마다 장변 상한에 맞춘 배율로 렌더 → JPEG → 새 페이지에 꽉 채워 그리기.
    // 이미지는 페이지 처리 직후 참조를 놓아 힙을 페이지 한 장 분량으로 묶는다
    private byte[] render(PDDocument source, int fromIndex, int toIndex, int targetLongEdgePx) {
        try (PDDocument part = new PDDocument(IOUtils.createTempFileOnlyStreamCache());
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            PDFRenderer renderer = new PDFRenderer(source);
            renderer.setSubsamplingAllowed(true);
            for (int i = fromIndex; i <= toIndex; i++) {
                PDRectangle box = source.getPage(i).getMediaBox();
                float scale = targetLongEdgePx / Math.max(box.getWidth(), box.getHeight());
                BufferedImage image = renderer.renderImage(i, scale, ImageType.RGB);
                PDImageXObject xObject = JPEGFactory.createFromImage(part, image, jpegQuality);
                int rotation = Math.floorMod(source.getPage(i).getRotation(), 360);
                boolean swap = rotation == 90 || rotation == 270;
                float width = swap ? box.getHeight() : box.getWidth();
                float height = swap ? box.getWidth() : box.getHeight();
                PDPage page = new PDPage(new PDRectangle(width, height));
                part.addPage(page);
                try (PDPageContentStream content = new PDPageContentStream(part, page)) {
                    content.drawImage(xObject, 0, 0, width, height);
                }
            }
            part.save(out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new PdfProcessingException("슬라이스 다운샘플에 실패했습니다", e);
        }
    }

    private static void logResult(int fromIndex, int toIndex, int targetLongEdgePx, int bytes, long maxBytes) {
        log.info("슬라이스 다운샘플 [pages={}-{}, longEdgePx={}, bytes={}, limit={}, fits={}]", fromIndex + 1,
                toIndex + 1, targetLongEdgePx, bytes, maxBytes, bytes <= maxBytes);
    }
}
