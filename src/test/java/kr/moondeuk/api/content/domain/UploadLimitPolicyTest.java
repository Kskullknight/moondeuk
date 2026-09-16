package kr.moondeuk.api.content.domain;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class UploadLimitPolicyTest {

    private static final long LIMIT = 4_718_592L;

    @Nested
    class 소스_크기_판정 {

        @Test
        void 한도와_같은_크기는_초과가_아니다() {
            // given
            UploadLimitPolicy policy = new UploadLimitPolicy(LIMIT);

            // when
            boolean exceeds = policy.exceedsSourceSize(LIMIT);

            // then
            assertThat(exceeds).isFalse();
        }

        @Test
        void 한도보다_1바이트_크면_초과다() {
            // given
            UploadLimitPolicy policy = new UploadLimitPolicy(LIMIT);

            // when
            boolean exceeds = policy.exceedsSourceSize(LIMIT + 1);

            // then
            assertThat(exceeds).isTrue();
        }

        @Test
        void 기준값을_그대로_노출한다() {
            // given
            UploadLimitPolicy policy = new UploadLimitPolicy(LIMIT);

            // when & then
            assertThat(policy.getMaxSourceSizeBytes()).isEqualTo(LIMIT);
        }

        @Test
        void 기본_한도_30MB는_정확히_같은_크기를_허용하고_1바이트_초과를_거부한다() {
            UploadLimitPolicy policy = new UploadLimitPolicy(31_457_280L);

            assertThat(policy.exceedsSourceSize(31_457_280L)).isFalse();
            assertThat(policy.exceedsSourceSize(31_457_281L)).isTrue();
        }
    }

    @Nested
    class 설정값_검증 {

        @Test
        void 한도가_0이면_생성_시_예외를_던진다() {
            // when & then
            assertThatThrownBy(() -> new UploadLimitPolicy(0L))
                    .isInstanceOf(IllegalArgumentException.class);
        }

        @Test
        void 한도가_음수면_생성_시_예외를_던진다() {
            // when & then
            assertThatThrownBy(() -> new UploadLimitPolicy(-1L))
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }
}
