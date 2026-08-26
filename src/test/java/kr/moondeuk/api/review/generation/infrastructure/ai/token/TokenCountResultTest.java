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
        void 토큰_수를_보존한다() {
            // given & when
            TokenCountResult result = new TokenCountResult(123);

            // then
            assertThat(result.inputTokens()).isEqualTo(123);
        }

        @Test
        void 토큰_수_0은_허용한다() {
            // given & when
            TokenCountResult result = new TokenCountResult(0);

            // then
            assertThat(result.inputTokens()).isZero();
        }

        @Test
        void 음수_토큰_수는_거부한다() {
            // when & then
            assertThatIllegalArgumentException()
                    .isThrownBy(() -> new TokenCountResult(-1));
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
