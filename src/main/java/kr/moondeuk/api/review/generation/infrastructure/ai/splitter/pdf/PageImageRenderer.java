package kr.moondeuk.api.review.generation.infrastructure.ai.splitter.pdf;

import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.AffineTransform;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.ImageOutputStream;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.rendering.ImageType;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.springframework.stereotype.Component;

// 쪽 방향 판정용 이미지(DEV-629) — 쪽마다 장변 px 로 한 번 렌더해 JPEG 1장만 들고 있는다(PDFRenderer 가 /Rotate 를 반영해
// 뷰어에 보이는 방향 그대로). 0·90·180·270 회전본은 판정할 때 rotations() 로 만든다 — 쪽 수만큼 4벌을 미리 들고 있지 않으려고.
// 배율은 PdfSliceRasterizer 와 같은 "장변 px" 방식이되 /Rotate 90·270 이면 렌더 결과의 가로·세로가 바뀌므로 장변은
// CropBox 의 긴 변으로 잡는다(회전과 무관하게 같은 값). 호출자가 연 문서를 받으며 닫지 않는다.
@Component
public class PageImageRenderer {

    public static final String MIME_TYPE = "image/jpeg";
    static final float JPEG_QUALITY = 0.85f;
    static final float PREVIEW_QUALITY = 0.7f;

    // page 는 1-base, pdfRotate 는 원본 /Rotate(렌더에 반영됨), width·height 는 jpeg px
    public record PageImage(int page, int pdfRotate, int width, int height, byte[] jpeg) {
    }

    // pageFrom·pageTo 는 1-base 양끝 포함. pageTo 가 문서 쪽수를 넘으면 문서 끝까지, pageFrom 이 넘으면 예외
    public List<PageImage> render(PDDocument document, int pageFrom, int pageTo, int longEdgePx) {
        int pageCount = document.getNumberOfPages();
        if (pageFrom > pageCount) {
            throw new IllegalArgumentException("시작 쪽 " + pageFrom + " 이 문서 쪽수 " + pageCount + " 를 넘습니다");
        }
        int last = Math.min(pageTo, pageCount);
        PDFRenderer renderer = renderer(document);
        List<PageImage> pages = new ArrayList<>();
        for (int page = pageFrom; page <= last; page++) {
            pages.add(renderPage(renderer, document, page, longEdgePx));
        }
        return pages;
    }

    // 한 쪽씩 렌더하는 호출자(PdfSlicingService — 렌더된 쪽부터 판정을 출발시킨다)용. 같은 문서의 쪽들은 renderer 하나를 공유한다
    public PDFRenderer renderer(PDDocument document) {
        PDFRenderer renderer = new PDFRenderer(document);
        renderer.setSubsamplingAllowed(true);
        return renderer;
    }

    // page 는 1-base
    public PageImage renderPage(PDFRenderer renderer, PDDocument document, int page, int longEdgePx) {
        try {
            PDPage pdPage = document.getPage(page - 1);
            PDRectangle box = pdPage.getCropBox();
            float scale = longEdgePx / Math.max(box.getWidth(), box.getHeight());
            BufferedImage image = renderer.renderImage(page - 1, scale, ImageType.RGB);
            return new PageImage(page, Math.floorMod(pdPage.getRotation(), 360), image.getWidth(), image.getHeight(),
                    jpeg(image, JPEG_QUALITY));
        } catch (IOException e) {
            throw new UncheckedIOException("PDF 페이지 렌더에 실패했습니다", e);
        }
    }

    // 시계 0·90·180·270 으로 돌린 JPEG 4장(키 = 각도, 0 은 원본 바이트 그대로)
    public static Map<Integer, byte[]> rotations(byte[] jpeg) {
        BufferedImage image = decode(jpeg);
        Map<Integer, byte[]> rotations = new LinkedHashMap<>();
        rotations.put(0, jpeg);
        for (int angle : List.of(90, 180, 270)) {
            rotations.put(angle, encode(rotateClockwise(image, angle), JPEG_QUALITY));
        }
        return rotations;
    }

    // 렌더 결과와 같은 품질의 JPEG — 렌더 없이 만든 판정 이미지(JpxPageImageSource)도 같은 바이트 규격으로 맞춘다
    public static byte[] toJpeg(BufferedImage image) {
        return encode(image, JPEG_QUALITY);
    }

    // 화면 확인용 작은 JPEG
    public static byte[] preview(byte[] jpeg, int longEdgePx) {
        return encode(scaleToLongEdge(decode(jpeg), longEdgePx), PREVIEW_QUALITY);
    }

    // 시계방향 회전 — 90·270 은 가로·세로가 바뀐다
    public static BufferedImage rotateClockwise(BufferedImage source, int angle) {
        int normalized = Math.floorMod(angle, 360);
        if (normalized == 0) {
            return source;
        }
        boolean swap = normalized == 90 || normalized == 270;
        int width = swap ? source.getHeight() : source.getWidth();
        int height = swap ? source.getWidth() : source.getHeight();
        BufferedImage rotated = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = rotated.createGraphics();
        try {
            AffineTransform transform = new AffineTransform();
            transform.translate(width / 2.0, height / 2.0);
            transform.rotate(Math.toRadians(normalized));
            transform.translate(-source.getWidth() / 2.0, -source.getHeight() / 2.0);
            graphics.drawImage(source, transform, null);
        } finally {
            graphics.dispose();
        }
        return rotated;
    }

    private static BufferedImage scaleToLongEdge(BufferedImage source, int longEdgePx) {
        double scale = Math.min(1.0, (double) longEdgePx / Math.max(source.getWidth(), source.getHeight()));
        int width = Math.max(1, (int) Math.round(source.getWidth() * scale));
        int height = Math.max(1, (int) Math.round(source.getHeight() * scale));
        BufferedImage scaled = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = scaled.createGraphics();
        try {
            graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            graphics.drawImage(source, 0, 0, width, height, null);
        } finally {
            graphics.dispose();
        }
        return scaled;
    }

    private static BufferedImage decode(byte[] jpeg) {
        try {
            BufferedImage image = ImageIO.read(new ByteArrayInputStream(jpeg));
            if (image == null) {
                throw new IllegalArgumentException("JPEG 를 읽을 수 없습니다");
            }
            return image;
        } catch (IOException e) {
            throw new UncheckedIOException("JPEG 디코드에 실패했습니다", e);
        }
    }

    private static byte[] encode(BufferedImage image, float quality) {
        try {
            return jpeg(image, quality);
        } catch (IOException e) {
            throw new UncheckedIOException("JPEG 인코드에 실패했습니다", e);
        }
    }

    private static byte[] jpeg(BufferedImage image, float quality) throws IOException {
        ImageWriter writer = ImageIO.getImageWritersByFormatName("jpeg").next();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ImageOutputStream output = ImageIO.createImageOutputStream(out)) {
            ImageWriteParam param = writer.getDefaultWriteParam();
            param.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
            param.setCompressionQuality(quality);
            writer.setOutput(output);
            writer.write(null, new IIOImage(image, null, null), param);
        } finally {
            writer.dispose();
        }
        return out.toByteArray();
    }
}
