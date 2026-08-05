package kr.moondeuk.api.shared.auth;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import kr.moondeuk.api.member.domain.repository.MemberRepository;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/**
 * 탈퇴(소프트 삭제)한 회원의 잔여 access token을 차단한다.
 * refresh token은 탈퇴 시점에 삭제되지만 access token은 stateless JWT라
 * 만료(15분)까지 서명이 유효하므로 회원 상태를 직접 확인한다.
 * 존재하지 않는 회원의 토큰은 서비스 레이어에서 404로 처리한다.
 *
 * @Component 를 붙이지 않는다 — SecurityConfig 에서 new 로 직접 생성해
 * security filter chain 에만 등록한다. @Component 를 달면 Spring Boot 가
 * 서블릿 필터로도 자동 등록해 이중 실행된다 (MdcMemberIdFilter 와 동일 방식).
 */
public class WithdrawnMemberFilter extends OncePerRequestFilter {

    private static final String WITHDRAWN_BODY =
            "{\"status\":401,\"detail\":\"탈퇴한 회원입니다.\",\"code\":\"MEMBER_WITHDRAWN\"}";

    private final MemberRepository memberRepository;

    public WithdrawnMemberFilter(MemberRepository memberRepository) {
        this.memberRepository = memberRepository;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        // 로그인·재발급 경로는 복구(재로그인) 흐름이 지나가야 한다
        return request.getRequestURI().startsWith("/api/auth/")
                ||("PATCH".equals(request.getMethod())
                    && "/api/members/me/restore".equals(request.getRequestURI()));
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication instanceof JwtAuthenticationToken jwtAuthentication) {
            String memberId = jwtAuthentication.getToken().getSubject();
            boolean withdrawn = memberRepository.findById(memberId)
                    .map(member -> member.isWithdrawn())
                    .orElse(false); // 존재하지 않는 회원은 컨트롤러가 404로 처리
            if (withdrawn) {
                writeWithdrawnResponse(response);
                return;
            }
        }
        filterChain.doFilter(request, response);
    }

    private void writeWithdrawnResponse(HttpServletResponse response) throws IOException {
        response.setStatus(HttpStatus.UNAUTHORIZED.value());
        response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        response.setCharacterEncoding("UTF-8");
        response.getWriter().write(WITHDRAWN_BODY);
    }
}
