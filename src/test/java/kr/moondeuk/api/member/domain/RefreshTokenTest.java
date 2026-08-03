package kr.moondeuk.api.member.domain;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

class RefreshTokenTest {

    @Nested
    class 리프레시_토큰_발급 {

        @Test
        void 해시와_회원식별자와_만료시각으로_토큰을_생성한다() {
            // given
            Instant expiresAt = Instant.now().plusSeconds(3600);

            // when
            RefreshToken token = RefreshToken.issue("hash-value", "member-1", expiresAt);

            // then
            assertThat(token.getTokenHash()).isEqualTo("hash-value");
            assertThat(token.getMemberId()).isEqualTo("member-1");
            assertThat(token.getExpiresAt()).isEqualTo(expiresAt);
        }
    }

    @Nested
    class 만료_판정 {

        @Test
        void 만료시각이_지났으면_만료된_토큰이다() {
            // given
            RefreshToken token = RefreshToken.issue("hash", "member-1", Instant.now().minusSeconds(1));

            // when & then
            assertThat(token.isExpired()).isTrue();
        }

        @Test
        void 만료시각_전이면_유효한_토큰이다() {
            // given
            RefreshToken token = RefreshToken.issue("hash", "member-1", Instant.now().plusSeconds(3600));

            // when & then
            assertThat(token.isExpired()).isFalse();
        }
    }
}
