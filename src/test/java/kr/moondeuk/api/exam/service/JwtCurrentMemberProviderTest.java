package kr.moondeuk.api.exam.service;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class JwtCurrentMemberProviderTest {

    private final JwtCurrentMemberProvider provider = new JwtCurrentMemberProvider();

    @AfterEach
    void clearContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void JWT_subject를_memberId로_반환한다() {
        Jwt jwt = Jwt.withTokenValue("token")
                .header("alg", "RS256")
                .subject("member-1")
                .issuedAt(Instant.now())
                .expiresAt(Instant.now().plusSeconds(60))
                .build();
        SecurityContextHolder.getContext()
                .setAuthentication(new TestingAuthenticationToken(jwt, "n/a"));

        assertThat(provider.currentMemberId()).isEqualTo("member-1");
    }

    @Test
    void 인증_없으면_예외() {
        assertThatThrownBy(provider::currentMemberId)
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void principal이_JWT가_아니면_예외() {
        SecurityContextHolder.getContext()
                .setAuthentication(new TestingAuthenticationToken("plain-user", "n/a"));

        assertThatThrownBy(provider::currentMemberId)
                .isInstanceOf(IllegalStateException.class);
    }
}
