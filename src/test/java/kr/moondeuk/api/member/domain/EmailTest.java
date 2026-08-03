package kr.moondeuk.api.member.domain;

import kr.moondeuk.api.member.exception.InvalidEmailException;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class EmailTest {

    @Nested
    class 이메일_생성 {

        @Test
        void 정상_이메일은_공백을_제거하고_소문자로_정규화한다() {
            // given
            String raw = "  User@Example.COM  ";

            // when
            Email email = new Email(raw);

            // then
            assertThat(email.value()).isEqualTo("user@example.com");
        }

        @Test
        void null이거나_빈_값이면_InvalidEmailException을_던진다() {
            // when & then
            assertThatThrownBy(() -> new Email(null)).isInstanceOf(InvalidEmailException.class);
            assertThatThrownBy(() -> new Email("   ")).isInstanceOf(InvalidEmailException.class);
        }

        @Test
        void 이메일_형식이_아니면_InvalidEmailException을_던진다() {
            // when & then
            assertThatThrownBy(() -> new Email("not-an-email"))
                    .isInstanceOf(InvalidEmailException.class);
            assertThatThrownBy(() -> new Email("user@no-tld"))
                    .isInstanceOf(InvalidEmailException.class);
        }
    }
}
