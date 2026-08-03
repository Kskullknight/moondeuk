package kr.moondeuk.api.shared.logging;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

class MdcMemberIdFilterTest {

    private final MdcMemberIdFilter filter = new MdcMemberIdFilter();

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void 인증된_요청_동안_MDC에_userId가_있고_끝나면_제거된다() throws Exception {
        Jwt jwt = Jwt.withTokenValue("t").header("alg", "RS256").subject("member-42").build();
        SecurityContextHolder.getContext().setAuthentication(new JwtAuthenticationToken(jwt, List.of()));
        AtomicReference<String> seenInChain = new AtomicReference<>();

        filter.doFilter(new MockHttpServletRequest(), new MockHttpServletResponse(),
                (req, res) -> seenInChain.set(MDC.get("userId")));

        assertThat(seenInChain.get()).isEqualTo("member-42");
        assertThat(MDC.get("userId")).isNull();
    }

    @Test
    void 미인증_요청은_MDC에_userId가_없다() throws Exception {
        AtomicReference<String> seenInChain = new AtomicReference<>();

        filter.doFilter(new MockHttpServletRequest(), new MockHttpServletResponse(),
                (req, res) -> seenInChain.set(MDC.get("userId")));

        assertThat(seenInChain.get()).isNull();
    }
}
