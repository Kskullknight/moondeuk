package kr.moondeuk.api.exam.service;

import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Component;

// SecurityConfig(oauth2ResourceServer)가 검증해 SecurityContext에 넣은 JWT의 subject(=memberId)를 읽는다.
@Component
public class JwtCurrentMemberProvider implements CurrentMemberProvider {

    @Override
    public String currentMemberId() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !(authentication.getPrincipal() instanceof Jwt jwt)) {
            throw new IllegalStateException("인증된 JWT가 없습니다");
        }
        return jwt.getSubject();
    }
}
