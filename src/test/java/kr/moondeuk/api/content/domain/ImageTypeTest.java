package kr.moondeuk.api.content.domain;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;

class ImageTypeTest {

    @Nested
    class 매직_바이트_판정 {

        @Test
        void PNG_시그니처를_판정한다() {
            // given
            byte[] head = {(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A};

            // when & then
            assertThat(ImageType.fromMagicBytes(head)).isEqualTo(ImageType.PNG);
        }

        @Test
        void JPEG_시그니처를_판정한다() {
            // given
            byte[] head = {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0};

            // when & then
            assertThat(ImageType.fromMagicBytes(head)).isEqualTo(ImageType.JPEG);
        }

        @Test
        void GIF_시그니처를_판정한다() {
            // given
            byte[] head = "GIF89a".getBytes(StandardCharsets.US_ASCII);

            // when & then
            assertThat(ImageType.fromMagicBytes(head)).isEqualTo(ImageType.GIF);
        }

        @Test
        void WEBP_시그니처를_판정한다() {
            // given — RIFF <size 4byte> WEBP
            byte[] head = {'R', 'I', 'F', 'F', 0x01, 0x02, 0x03, 0x04, 'W', 'E', 'B', 'P'};

            // when & then
            assertThat(ImageType.fromMagicBytes(head)).isEqualTo(ImageType.WEBP);
        }

        @Test
        void RIFF지만_WEBP가_아니면_OTHER다() {
            // given — RIFF 컨테이너의 WAV 파일
            byte[] head = {'R', 'I', 'F', 'F', 0x01, 0x02, 0x03, 0x04, 'W', 'A', 'V', 'E'};

            // when & then
            assertThat(ImageType.fromMagicBytes(head)).isEqualTo(ImageType.OTHER);
        }

        @Test
        void 알_수_없는_시그니처는_OTHER다() {
            // given
            byte[] head = "<svg xmlns=".getBytes(StandardCharsets.US_ASCII);

            // when & then
            assertThat(ImageType.fromMagicBytes(head)).isEqualTo(ImageType.OTHER);
        }

        @Test
        void 시그니처보다_짧은_바이트는_OTHER다() {
            // given
            byte[] head = {(byte) 0x89, 'P'};

            // when & then
            assertThat(ImageType.fromMagicBytes(head)).isEqualTo(ImageType.OTHER);
        }

        @Test
        void null이면_OTHER다() {
            // when & then
            assertThat(ImageType.fromMagicBytes(null)).isEqualTo(ImageType.OTHER);
        }
    }

    @Nested
    class 첨부_가능_판정 {

        @Test
        void 베드록_지원_형식은_첨부_가능하다() {
            // when & then
            assertThat(ImageType.PNG.isAttachable()).isTrue();
            assertThat(ImageType.JPEG.isAttachable()).isTrue();
            assertThat(ImageType.GIF.isAttachable()).isTrue();
            assertThat(ImageType.WEBP.isAttachable()).isTrue();
        }

        @Test
        void OTHER는_첨부할_수_없다() {
            // when & then
            assertThat(ImageType.OTHER.isAttachable()).isFalse();
        }
    }
}
