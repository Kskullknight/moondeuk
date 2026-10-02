package kr.moondeuk.api.review.generation.exception;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

class TokenCountExceptionTest {

    @Nested
    class 입력_초과_불변식 {

        @Test
        void inputTooLong_팩토리는_INPUT_TOO_LONG_유형과_토큰_수를_담는다() {
            // given
            RuntimeException cause = new RuntimeException("prompt is too long");

            // when
            TokenCountException e = TokenCountException.inputTooLong("문서가 너무 깁니다.", 2_284_862, cause);

            // then
            assertThat(e.failureType()).isEqualTo(TokenCountException.FailureType.INPUT_TOO_LONG);
            assertThat(e.inputTokens()).isEqualTo(2_284_862);
            assertThat(e.getCause()).isSameAs(cause);
        }

        @Test
        void 일반_생성자로는_INPUT_TOO_LONG을_만들_수_없다() {
            // when & then - 토큰 수 없는 INPUT_TOO_LONG 은 정책 단계에서 언박싱 NPE 를 내므로 생성 시점에 막는다
            assertThatIllegalArgumentException()
                    .isThrownBy(() -> new TokenCountException(
                            TokenCountException.FailureType.INPUT_TOO_LONG, "토큰 수 없음"));
            assertThatIllegalArgumentException()
                    .isThrownBy(() -> new TokenCountException(
                            TokenCountException.FailureType.INPUT_TOO_LONG, "토큰 수 없음", new RuntimeException()));
        }

        @Test
        void 다른_유형에서_inputTokens를_읽으면_거부한다() {
            // given
            TokenCountException e = new TokenCountException(
                    TokenCountException.FailureType.PROVIDER_FAILURE, "provider 장애");

            // when & then
            assertThatIllegalStateException().isThrownBy(e::inputTokens);
        }
    }
}
