package kr.moondeuk.api.content.domain;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ImageDeliveryLimitsTest {

    private static final ImageDeliveryLimits LIMITS = new ImageDeliveryLimits(8000, 3_932_160L, 20);

    @Nested
    class 규격_판정 {

        @Test
        void 치수와_용량이_모두_한도_이내면_적합하다() {
            // when
            boolean fits = LIMITS.fits(8000, 8000, 3_932_160L);

            // then
            assertThat(fits).isTrue();
        }

        @Test
        void 너비가_한도를_1픽셀_넘으면_부적합하다() {
            // when
            boolean fits = LIMITS.fits(8001, 100, 1024L);

            // then
            assertThat(fits).isFalse();
        }

        @Test
        void 높이가_한도를_1픽셀_넘으면_부적합하다() {
            // when
            boolean fits = LIMITS.fits(100, 8001, 1024L);

            // then
            assertThat(fits).isFalse();
        }

        @Test
        void 용량이_한도를_1바이트_넘으면_부적합하다() {
            // when
            boolean fits = LIMITS.fits(100, 100, 3_932_161L);

            // then
            assertThat(fits).isFalse();
        }
    }

    @Nested
    class 설정값_검증 {

        @Test
        void 최대_치수가_0이면_생성_시_예외를_던진다() {
            // when & then
            assertThatThrownBy(() -> new ImageDeliveryLimits(0, 1L, 1))
                    .isInstanceOf(IllegalArgumentException.class);
        }

        @Test
        void 최대_용량이_0이면_생성_시_예외를_던진다() {
            // when & then
            assertThatThrownBy(() -> new ImageDeliveryLimits(1, 0L, 1))
                    .isInstanceOf(IllegalArgumentException.class);
        }

        @Test
        void 최대_장수가_음수면_생성_시_예외를_던진다() {
            // when & then
            assertThatThrownBy(() -> new ImageDeliveryLimits(1, 1L, -1))
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }
}
