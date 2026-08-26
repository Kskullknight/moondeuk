package kr.moondeuk.api.review.generation.infrastructure.ai.token;

import kr.moondeuk.api.review.generation.exception.TokenCountException;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

class TokenCountResultTest {

    @Nested
    class 결과_생성 {

        @Test
        void 텍스트와_이미지_토큰_수를_구분해_보존한다() {
            // given & when
            TokenCountResult result = new TokenCountResult(100, 27);

            // then
            assertThat(result.textTokens()).isEqualTo(100);
            assertThat(result.imageTokens()).isEqualTo(27);
        }

        @Test
        void 총합은_텍스트와_이미지의_합이다() {
            // given & when
            TokenCountResult result = new TokenCountResult(100, 27);

            // then
            assertThat(result.totalTokens()).isEqualTo(127);
        }

        @Test
        void 모두_0은_허용한다() {
            // given & when
            TokenCountResult result = new TokenCountResult(0, 0);

            // then
            assertThat(result.totalTokens()).isZero();
        }

        @Test
        void 음수_텍스트_토큰은_거부한다() {
            // when & then
            assertThatIllegalArgumentException()
                    .isThrownBy(() -> new TokenCountResult(-1, 0));
        }

        @Test
        void 음수_이미지_토큰은_거부한다() {
            // when & then
            assertThatIllegalArgumentException()
                    .isThrownBy(() -> new TokenCountResult(0, -1));
        }
    }

    @Nested
    class 토큰_계산_예외 {

        @Test
        void 실패_유형과_메시지를_보존한다() {
            // given & when
            TokenCountException exception = new TokenCountException(
                    TokenCountException.FailureType.INVALID_MEDIA, "손상된 PDF");

            // then
            assertThat(exception.failureType()).isEqualTo(TokenCountException.FailureType.INVALID_MEDIA);
            assertThat(exception.getMessage()).isEqualTo("손상된 PDF");
        }

        @Test
        void 원인_예외를_보존한다() {
            // given
            RuntimeException cause = new RuntimeException("root");

            // when
            TokenCountException exception = new TokenCountException(
                    TokenCountException.FailureType.PROVIDER_FAILURE, "provider 실패", cause);

            // then
            assertThat(exception.failureType()).isEqualTo(TokenCountException.FailureType.PROVIDER_FAILURE);
            assertThat(exception.getCause()).isSameAs(cause);
        }
    }
}
