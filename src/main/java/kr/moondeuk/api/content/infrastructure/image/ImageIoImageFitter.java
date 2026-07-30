package kr.moondeuk.api.content.infrastructure.image;

import kr.moondeuk.api.content.domain.ImageDeliveryLimits;
import kr.moondeuk.api.content.domain.ImageType;
import org.springframework.stereotype.Component;

import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.ImageInputStream;
import javax.imageio.stream.ImageOutputStream;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.Iterator;

// ImageIO 기반 구현. WebP 읽기는 JDK 기본 ImageIO가 못 하므로 TwelveMonkeys imageio-webp SPI에 의존한다.
// 알아둘 손실 두 가지:
//  - 축소하면 형식이 바뀐다(WebP·GIF → PNG/JPEG). 저장되는 건 원본이 아니라 파생본이다.
//  - 애니메이션 GIF를 축소하면 첫 프레임만 남는다. ImageIO는 애니메이션을 보존하지 못한다.
@Component
public class ImageIoImageFitter implements ImageFitter {

    private static final int MAX_ATTEMPTS = 8;
    private static final double SHRINK_FACTOR = 0.75;
    private static final float JPEG_QUALITY = 0.85f;

    @Override
    public FittedImage fit(byte[] source, ImageType type, ImageDeliveryLimits limits) {
        if (!type.isAttachable()) {
            // OTHER(SVG 등)는 디코드 불가 — 축소하지 않고 원본 그대로 이관한다
            return new FittedImage(source, ImageType.OTHER, 0, 0, false);
        }

        int[] dimensions = readDimensions(source);
        if (dimensions == null) {
            // 손상 바이트: 규격을 판정할 수 없으니 첨부 대상(OTHER)에서 빼되, 내용은 잃지 않는다
            return new FittedImage(source, ImageType.OTHER, 0, 0, false);
        }

        int width = dimensions[0];
        int height = dimensions[1];
        if (limits.fits(width, height, source.length)) {
            // 무손실 경로 보존 — 재인코딩 없이 바이트 그대로
            return new FittedImage(source, type, width, height, false);
        }

        return downscale(source, width, height, limits);
    }

    // 치수 확인은 헤더만 읽어 판정한다 — 규격 내 이미지에 전체 디코드 비용을 물리지 않는다.
    private int[] readDimensions(byte[] source) {
        try (ImageInputStream input = ImageIO.createImageInputStream(new ByteArrayInputStream(source))) {
            Iterator<ImageReader> readers = ImageIO.getImageReaders(input);
            if (!readers.hasNext()) {
                return null;
            }
            ImageReader reader = readers.next();
            try {
                reader.setInput(input, true, true);
                return new int[]{reader.getWidth(0), reader.getHeight(0)};
            } finally {
                reader.dispose();
            }
        } catch (IOException e) {
            return null;
        }
    }

    private FittedImage downscale(byte[] source, int width, int height, ImageDeliveryLimits limits) {
        BufferedImage image = decode(source);
        if (image == null) {
            // 헤더는 읽혔지만 본문 디코드 실패 — 손상 바이트와 같은 취급
            return new FittedImage(source, ImageType.OTHER, 0, 0, false);
        }

        // 투명도 있으면 PNG(JPEG는 알파를 못 담는다), 없으면 JPEG로 내보내 용량 상한도 함께 만족시킨다
        boolean hasAlpha = image.getColorModel().hasAlpha();
        ImageType targetType = hasAlpha ? ImageType.PNG : ImageType.JPEG;

        double scale = Math.min(1.0, (double) limits.maxDimension() / Math.max(width, height));
        for (int attempt = 0; attempt < MAX_ATTEMPTS; attempt++) {
            int targetWidth = clampDimension(width, scale, limits.maxDimension());
            int targetHeight = clampDimension(height, scale, limits.maxDimension());
            BufferedImage resized = resize(image, targetWidth, targetHeight, hasAlpha);
            byte[] encoded = encode(resized, targetType);
            if (limits.fits(targetWidth, targetHeight, encoded.length)) {
                return new FittedImage(encoded, targetType, targetWidth, targetHeight, true);
            }
            scale *= SHRINK_FACTOR;
        }
        throw new IllegalStateException(
                "이미지를 규격 내로 축소하지 못했습니다: %dx%d, %d bytes".formatted(width, height, source.length));
    }

    private BufferedImage decode(byte[] source) {
        try {
            return ImageIO.read(new ByteArrayInputStream(source));
        } catch (IOException e) {
            return null;
        }
    }

    private int clampDimension(int original, double scale, int maxDimension) {
        int scaled = (int) Math.round(original * scale);
        return Math.max(1, Math.min(scaled, maxDimension));
    }

    private BufferedImage resize(BufferedImage source, int width, int height, boolean hasAlpha) {
        BufferedImage resized = new BufferedImage(width, height,
                hasAlpha ? BufferedImage.TYPE_INT_ARGB : BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = resized.createGraphics();
        try {
            graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            graphics.drawImage(source, 0, 0, width, height, null);
        } finally {
            graphics.dispose();
        }
        return resized;
    }

    private byte[] encode(BufferedImage image, ImageType targetType) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try {
            if (targetType == ImageType.JPEG) {
                encodeJpeg(image, out);
            } else {
                ImageIO.write(image, "png", out);
            }
        } catch (IOException e) {
            throw new UncheckedIOException("이미지 재인코딩에 실패했습니다", e);
        }
        return out.toByteArray();
    }

    private void encodeJpeg(BufferedImage image, ByteArrayOutputStream out) throws IOException {
        ImageWriter writer = ImageIO.getImageWritersByFormatName("jpeg").next();
        try (ImageOutputStream output = ImageIO.createImageOutputStream(out)) {
            ImageWriteParam param = writer.getDefaultWriteParam();
            param.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
            param.setCompressionQuality(JPEG_QUALITY);
            writer.setOutput(output);
            writer.write(null, new IIOImage(image, null, null), param);
        } finally {
            writer.dispose();
        }
    }
}
