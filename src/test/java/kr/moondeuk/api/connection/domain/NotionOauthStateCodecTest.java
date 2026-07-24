package kr.moondeuk.api.connection.domain;

import kr.moondeuk.api.connection.exception.InvalidOauthStateException;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class NotionOauthStateCodecTest {

    NotionOauthStateCodec codec = new NotionOauthStateCodec("test-secret-key-32bytes-minimum!!");

    @Nested
    class state_발급 {

        @Test
        void 발급한_state를_검증하면_회원식별자가_복원된다() {
            // given
            String state = codec.issue("member-1", Duration.ofMinutes(10));

            // when
            String memberId = codec.verify(state);

            // then
            assertThat(memberId).isEqualTo("member-1");
        }

        @Test
        void 발급할_때마다_다른_state_값이_나온다() {
            // when
            String first = codec.issue("member-1", Duration.ofMinutes(10));
            String second = codec.issue("member-1", Duration.ofMinutes(10));

            // then
            assertThat(first).isNotEqualTo(second);
        }

        @Test
        void state는_URL_쿼리에_안전한_문자로만_구성된다() {
            // when
            String state = codec.issue("member-1", Duration.ofMinutes(10));

            // then
            assertThat(state).matches("[A-Za-z0-9_\\-.]+");
        }
    }

    @Nested
    class state_검증 {

        @Test
        void 만료된_state면_InvalidOauthStateException을_던진다() {
            // given
            String state = codec.issue("member-1", Duration.ofMinutes(-1));

            // when & then
            assertThatThrownBy(() -> codec.verify(state))
                    .isInstanceOf(InvalidOauthStateException.class);
        }

        @Test
        void 페이로드를_변조하면_서명_불일치로_거부한다() {
            // given
            String state = codec.issue("member-1", Duration.ofMinutes(10));
            String forgedPayload = java.util.Base64.getUrlEncoder().withoutPadding()
                    .encodeToString(("9999999999999:nonce:member-2").getBytes());
            String forged = forgedPayload + state.substring(state.indexOf('.'));

            // when & then
            assertThatThrownBy(() -> codec.verify(forged))
                    .isInstanceOf(InvalidOauthStateException.class);
        }

        @Test
        void 다른_비밀키로_서명한_state는_거부한다() {
            // given
            NotionOauthStateCodec other = new NotionOauthStateCodec("another-secret-key-32bytes-long!!");
            String state = other.issue("member-1", Duration.ofMinutes(10));

            // when & then
            assertThatThrownBy(() -> codec.verify(state))
                    .isInstanceOf(InvalidOauthStateException.class);
        }

        @Test
        void 형식이_아예_다른_문자열은_거부한다() {
            // when & then
            assertThatThrownBy(() -> codec.verify("unknown-state"))
                    .isInstanceOf(InvalidOauthStateException.class);
        }
    }
}
