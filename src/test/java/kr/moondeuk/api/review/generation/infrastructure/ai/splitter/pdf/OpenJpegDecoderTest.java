package kr.moondeuk.api.review.generation.infrastructure.ai.splitter.pdf;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Optional;

import javax.imageio.ImageIO;
import javax.imageio.ImageWriter;
import javax.imageio.stream.ImageOutputStream;

import org.junit.jupiter.api.Test;

// opj_decompress 래퍼 — 형식 판별·미설치 대체는 늘, 실제 디코드는 바이너리가 있는 환경(런타임 이미지·로컬)에서만 확인
class OpenJpegDecoderTest {

    @Test
    void 서명으로_JP2_와_J2K_를_구분하고_그_밖은_거른다() {
        assertThat(OpenJpegDecoder.extensionOf(new byte[]{0, 0, 0, 0x0C, 0x6A, 0x50, 0x20, 0x20, 0})).isEqualTo("jp2");
        assertThat(OpenJpegDecoder.extensionOf(new byte[]{(byte) 0xFF, 0x4F, (byte) 0xFF, 0x51, 0})).isEqualTo("j2k");
        assertThat(OpenJpegDecoder.extensionOf(new byte[]{(byte) 0xFF, (byte) 0xD8, (byte) 0xFF})).isNull();
        assertThat(OpenJpegDecoder.extensionOf(new byte[0])).isNull();
    }

    @Test
    void 바이너리가_없으면_빈_값이고_이후엔_실행을_시도하지_않는다() throws IOException {
        OpenJpegDecoder decoder = new OpenJpegDecoder("/nonexistent/opj_decompress", 5);
        byte[] jp2 = jp2(64, 32);

        assertThat(decoder.decode(jp2, 1)).isEmpty();
        assertThat(decoder.decode(jp2, 1)).isEmpty();
    }

    @Test
    void 해상도_단계만큼_줄여_디코드한다() throws IOException {
        assumeTrue(opjInstalled(), "opj_decompress 가 없는 환경");
        OpenJpegDecoder decoder = new OpenJpegDecoder("opj_decompress", 30);

        Optional<BufferedImage> image = decoder.decode(jp2(256, 128), 1);

        assertThat(image).hasValueSatisfying(i -> {
            assertThat(i.getWidth()).isEqualTo(128);
            assertThat(i.getHeight()).isEqualTo(64);
        });
    }

    // jai-imageio-jpeg2000(PDFBox 스캔 코덱으로 이미 의존) 의 인코더로 JP2 를 만든다
    private static byte[] jp2(int width, int height) throws IOException {
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        ImageWriter writer = ImageIO.getImageWritersByFormatName("jpeg2000").next();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ImageOutputStream stream = ImageIO.createImageOutputStream(out)) {
            writer.setOutput(stream);
            writer.write(image);
        } finally {
            writer.dispose();
        }
        return out.toByteArray();
    }

    private static boolean opjInstalled() {
        try {
            Process process = new ProcessBuilder("opj_decompress", "-h").redirectErrorStream(true)
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
            process.waitFor();
            return true;
        } catch (IOException e) {
            return false;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }
}
