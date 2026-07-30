package kr.moondeuk.api.content.infrastructure.image;

import kr.moondeuk.api.content.domain.ImageDeliveryLimits;
import kr.moondeuk.api.content.domain.ImageType;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriter;
import javax.imageio.stream.ImageOutputStream;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Random;

import static org.assertj.core.api.Assertions.assertThat;

class ImageIoImageFitterTest {

    private static final ImageDeliveryLimits BEDROCK_LIMITS = new ImageDeliveryLimits(8000, 3_932_160L, 20);

    private final ImageIoImageFitter fitter = new ImageIoImageFitter();

    @Nested
    class 규격_내_이미지 {

        @Test
        void 규격_내면_바이트를_그대로_반환한다() throws IOException {
            // given
            byte[] source = png(120, 80, false, Color.RED);

            // when
            FittedImage fitted = fitter.fit(source, ImageType.PNG, BEDROCK_LIMITS);

            // then — 재인코딩 없이 원본 바이트 동일성 유지 (무손실 경로 보존)
            assertThat(fitted.bytes()).isSameAs(source);
            assertThat(fitted.type()).isEqualTo(ImageType.PNG);
            assertThat(fitted.width()).isEqualTo(120);
            assertThat(fitted.height()).isEqualTo(80);
            assertThat(fitted.downscaled()).isFalse();
        }

        @Test
        void 정확히_한도_치수면_손대지_않는다() throws IOException {
            // given — 경계값: 8,000px는 초과가 아니다
            byte[] source = png(8000, 10, false, Color.RED);

            // when
            FittedImage fitted = fitter.fit(source, ImageType.PNG, BEDROCK_LIMITS);

            // then
            assertThat(fitted.bytes()).isSameAs(source);
            assertThat(fitted.width()).isEqualTo(8000);
        }
    }

    @Nested
    class 치수_초과 {

        @Test
        void 한도를_넘는_장변을_기준으로_축소한다() throws IOException {
            // given
            byte[] source = png(8001, 100, false, Color.RED);

            // when
            FittedImage fitted = fitter.fit(source, ImageType.PNG, BEDROCK_LIMITS);

            // then — 비율 유지 축소, 규격 내 수렴
            assertThat(fitted.width()).isLessThanOrEqualTo(8000);
            assertThat(fitted.height()).isLessThanOrEqualTo(8000);
            assertThat(fitted.downscaled()).isTrue();
            assertThat(fitted.bytes().length).isLessThanOrEqualTo(3_932_160);
            assertThat(dimensionsOf(fitted.bytes())[0]).isEqualTo(fitted.width());
        }

        @Test
        void 투명도가_없으면_JPEG로_재인코딩한다() throws IOException {
            // given
            byte[] source = png(300, 200, false, Color.RED);
            ImageDeliveryLimits limits = new ImageDeliveryLimits(100, 3_932_160L, 20);

            // when
            FittedImage fitted = fitter.fit(source, ImageType.PNG, limits);

            // then
            assertThat(fitted.type()).isEqualTo(ImageType.JPEG);
            assertThat(ImageType.fromMagicBytes(fitted.bytes())).isEqualTo(ImageType.JPEG);
            assertThat(fitted.width()).isEqualTo(100);
        }

        @Test
        void 투명도가_있으면_PNG로_유지한다() throws IOException {
            // given
            byte[] source = png(300, 200, true, new Color(255, 0, 0, 128));
            ImageDeliveryLimits limits = new ImageDeliveryLimits(100, 3_932_160L, 20);

            // when
            FittedImage fitted = fitter.fit(source, ImageType.PNG, limits);

            // then — JPEG는 알파를 못 담는다
            assertThat(fitted.type()).isEqualTo(ImageType.PNG);
            assertThat(ImageType.fromMagicBytes(fitted.bytes())).isEqualTo(ImageType.PNG);
            assertThat(fitted.width()).isEqualTo(100);
        }
    }

    @Nested
    class 용량_초과 {

        @Test
        void 치수는_규격_내라도_용량이_넘으면_재인코딩으로_줄인다() throws IOException {
            // given — 노이즈 PNG는 압축이 안 돼 용량이 크다
            byte[] source = noisePng(200, 150);
            ImageDeliveryLimits limits = new ImageDeliveryLimits(8000, source.length - 1, 20);

            // when
            FittedImage fitted = fitter.fit(source, ImageType.PNG, limits);

            // then
            assertThat(fitted.bytes().length).isLessThanOrEqualTo(source.length - 1);
        }

        @Test
        void 한_번의_축소로_부족하면_수렴할_때까지_재시도한다() throws IOException {
            // given — 상한을 아주 낮게 잡아 여러 번의 축소를 강제한다
            byte[] source = noisePng(400, 300);
            ImageDeliveryLimits limits = new ImageDeliveryLimits(8000, 3_000L, 20);

            // when
            FittedImage fitted = fitter.fit(source, ImageType.PNG, limits);

            // then
            assertThat(fitted.bytes().length).isLessThanOrEqualTo(3_000);
            assertThat(fitted.width()).isGreaterThan(0);
        }
    }

    @Nested
    class 형식_처리 {

        @Test
        void WebP를_읽어_규격_내면_그대로_통과시킨다() throws IOException {
            // given — JDK 기본 ImageIO는 WebP를 못 읽는다. TwelveMonkeys SPI가 필요한 이유.
            byte[] source = webpFixture();

            // when
            FittedImage fitted = fitter.fit(source, ImageType.WEBP, BEDROCK_LIMITS);

            // then
            assertThat(fitted.bytes()).isSameAs(source);
            assertThat(fitted.type()).isEqualTo(ImageType.WEBP);
            assertThat(fitted.width()).isEqualTo(550);
            assertThat(fitted.height()).isEqualTo(368);
        }

        @Test
        void WebP도_한도를_넘으면_축소한다() throws IOException {
            // given
            byte[] source = webpFixture();
            ImageDeliveryLimits limits = new ImageDeliveryLimits(300, 3_932_160L, 20);

            // when
            FittedImage fitted = fitter.fit(source, ImageType.WEBP, limits);

            // then — 축소하면 형식이 바뀐다 (WebP → JPEG/PNG)
            assertThat(fitted.width()).isEqualTo(300);
            assertThat(fitted.type()).isIn(ImageType.JPEG, ImageType.PNG);
            assertThat(ImageType.fromMagicBytes(fitted.bytes())).isEqualTo(fitted.type());
        }

        @Test
        void 애니메이션_GIF를_축소하면_첫_프레임만_남는다() throws IOException {
            // given — 1프레임 빨강, 2프레임 파랑
            byte[] source = animatedGif(Color.RED, Color.BLUE, 120, 90);
            ImageDeliveryLimits limits = new ImageDeliveryLimits(60, 3_932_160L, 20);

            // when
            FittedImage fitted = fitter.fit(source, ImageType.GIF, limits);

            // then — 첫 프레임(빨강)의 정지 이미지가 된다
            assertThat(fitted.width()).isEqualTo(60);
            assertThat(fitted.type()).isNotEqualTo(ImageType.GIF);
            BufferedImage decoded = ImageIO.read(new ByteArrayInputStream(fitted.bytes()));
            Color center = new Color(decoded.getRGB(30, 22));
            assertThat(center.getRed()).isGreaterThan(200);
            assertThat(center.getBlue()).isLessThan(60);
        }

        @Test
        void OTHER_형식은_축소하지_않고_그대로_통과시킨다() {
            // given — SVG 등 디코드 불가 형식: 이관은 하되 LLM 첨부는 하지 않는다
            byte[] source = "<svg xmlns=\"http://www.w3.org/2000/svg\"/>".getBytes(StandardCharsets.UTF_8);

            // when
            FittedImage fitted = fitter.fit(source, ImageType.OTHER, BEDROCK_LIMITS);

            // then
            assertThat(fitted.bytes()).isSameAs(source);
            assertThat(fitted.type()).isEqualTo(ImageType.OTHER);
        }

        @Test
        void 손상된_바이트는_OTHER로_강등해_원본을_보존한다() {
            // given — PNG 시그니처 뒤가 쓰레기라 디코드 불가
            byte[] source = new byte[64];
            source[0] = (byte) 0x89;
            source[1] = 'P';
            source[2] = 'N';
            source[3] = 'G';

            // when
            FittedImage fitted = fitter.fit(source, ImageType.PNG, BEDROCK_LIMITS);

            // then — 판정 불가 이미지는 첨부 대상에서 빼되 내용은 잃지 않는다
            assertThat(fitted.bytes()).isSameAs(source);
            assertThat(fitted.type()).isEqualTo(ImageType.OTHER);
            assertThat(fitted.downscaled()).isFalse();
        }
    }

    // ── 테스트 이미지 생성 도우미 ──────────────────────────────────────────

    private static byte[] png(int width, int height, boolean transparent, Color color) throws IOException {
        BufferedImage image = new BufferedImage(width, height,
                transparent ? BufferedImage.TYPE_INT_ARGB : BufferedImage.TYPE_INT_RGB);
        Graphics2D g = image.createGraphics();
        try {
            g.setColor(color);
            g.fillRect(0, 0, width, height);
        } finally {
            g.dispose();
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(image, "png", out);
        return out.toByteArray();
    }

    private static byte[] noisePng(int width, int height) throws IOException {
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        Random random = new Random(42);
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                image.setRGB(x, y, random.nextInt());
            }
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(image, "png", out);
        return out.toByteArray();
    }

    private static byte[] animatedGif(Color first, Color second, int width, int height) throws IOException {
        ImageWriter writer = ImageIO.getImageWritersByFormatName("gif").next();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ImageOutputStream ios = ImageIO.createImageOutputStream(out)) {
            writer.setOutput(ios);
            writer.prepareWriteSequence(null);
            for (Color color : List.of(first, second)) {
                BufferedImage frame = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
                Graphics2D g = frame.createGraphics();
                try {
                    g.setColor(color);
                    g.fillRect(0, 0, width, height);
                } finally {
                    g.dispose();
                }
                writer.writeToSequence(new IIOImage(frame, null, null), writer.getDefaultWriteParam());
            }
            writer.endWriteSequence();
        } finally {
            writer.dispose();
        }
        return out.toByteArray();
    }

    private byte[] webpFixture() throws IOException {
        try (var in = getClass().getResourceAsStream("/images/sample-550x368.webp")) {
            return in.readAllBytes();
        }
    }

    private static int[] dimensionsOf(byte[] bytes) throws IOException {
        BufferedImage image = ImageIO.read(new ByteArrayInputStream(bytes));
        return new int[]{image.getWidth(), image.getHeight()};
    }
}
