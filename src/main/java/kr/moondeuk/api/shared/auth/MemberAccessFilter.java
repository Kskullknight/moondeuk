package kr.moondeuk.api.shared.auth;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import kr.moondeuk.api.member.domain.Member;
import kr.moondeuk.api.member.domain.repository.MemberRepository;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.Optional;

/**
 * 인증된 요청의 회원 상태를 검사해 차단한다 — 회원 조회는 요청당 1회, 검사는 탈퇴 → 약관 순서.
 *
 * <p>탈퇴 검사: 탈퇴(소프트 삭제)한 회원의 잔여 access token을 차단한다.
 * refresh token은 탈퇴 시점에 삭제되지만 access token은 stateless JWT라
 * 만료(15분)까지 서명이 유효하므로 회원 상태를 직접 확인한다.
 *
 * <p>약관 검사(DEV-383): 약관에 동의하지 않은 회원의 일반 API 사용을 403으로 차단한다.
 * 기본은 동의 여부(불리언)만 검사하고, 강제 모드(app.terms.enforce-current-version=true)에서는
 * 현재 버전 미동의(구판 동의자)도 차단한다 — 활성화 전에 클라이언트의 전역 403 처리 배포가 선행되어야 한다.
 *
 * <p>존재하지 않는 회원의 토큰은 서비스 레이어에서 404로 처리한다.
 *
 * <p>@Component 를 붙이지 않는다 — SecurityConfig 에서 new 로 직접 생성해
 * security filter chain 에만 등록한다. @Component 를 달면 Spring Boot 가
 * 서블릿 필터로도 자동 등록해 이중 실행된다 (MdcMemberIdFilter 와 동일 방식).
 */
// TODO(DEV-383 후속): 강제 모드 활성화 배포 순서 — ① 컬럼·동의 API·로그인 플래그 배포
//  ② 최신 약관을 표시하고 임의 API의 403(TERMS_NOT_AGREED)을 약관 화면으로 연결하는 클라이언트 배포
//  ③ 지원 앱 버전 확인 후 app.terms.enforce-current-version=true 적용.
//  구버전 앱에 최신 약관 콘텐츠를 내려줄 수단(약관 문서 URL/식별자)도 함께 필요하다.
public class MemberAccessFilter extends OncePerRequestFilter {

    private static final String WITHDRAWN_BODY =
            "{\"status\":401,\"detail\":\"탈퇴한 회원입니다.\",\"code\":\"MEMBER_WITHDRAWN\"}";
    private static final String TERMS_NOT_AGREED_BODY =
            "{\"status\":403,\"detail\":\"약관 동의가 필요합니다.\",\"code\":\"TERMS_NOT_AGREED\"}";

    private final MemberRepository memberRepository;
    private final String currentTermsVersion;
    private final boolean enforceCurrentVersion;

    public MemberAccessFilter(MemberRepository memberRepository,
                              String currentTermsVersion,
                              boolean enforceCurrentVersion) {
        this.memberRepository = memberRepository;
        this.currentTermsVersion = currentTermsVersion;
        this.enforceCurrentVersion = enforceCurrentVersion;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return withdrawnCheckSkipped(request) && termsCheckSkipped(request);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication instanceof JwtAuthenticationToken jwtAuthentication) {
            String memberId = jwtAuthentication.getToken().getSubject();
            Optional<Member> member = memberRepository.findById(memberId);
            if (member.isPresent()) { // 존재하지 않는 회원은 컨트롤러가 404로 처리
                if (!withdrawnCheckSkipped(request) && member.get().isWithdrawn()) {
                    write(response, HttpStatus.UNAUTHORIZED, WITHDRAWN_BODY);
                    return;
                }
                if (!termsCheckSkipped(request) && !hasAgreedForAccess(member.get())) {
                    write(response, HttpStatus.FORBIDDEN, TERMS_NOT_AGREED_BODY);
                    return;
                }
            }
        }
        filterChain.doFilter(request, response);
    }

    // 로그인·재발급 경로는 복구(재로그인) 흐름이 지나가야 한다
    private boolean withdrawnCheckSkipped(HttpServletRequest request) {
        return request.getRequestURI().startsWith("/api/auth/")
                || ("PATCH".equals(request.getMethod())
                    && "/api/members/me/restore".equals(request.getRequestURI()));
    }

    // 동의하러 가는 길(terms)과 계정 자기결정권(탈퇴)은 미동의 상태에서도 열려 있어야 한다
    private boolean termsCheckSkipped(HttpServletRequest request) {
        return withdrawnCheckSkipped(request)
                || request.getRequestURI().startsWith("/api/members/me/terms")
                || ("DELETE".equals(request.getMethod())
                    && "/api/members/me".equals(request.getRequestURI()));
    }

    private boolean hasAgreedForAccess(Member member) {
        return enforceCurrentVersion
                ? member.hasAgreedTo(currentTermsVersion)
                : member.isTermsAgreed();
    }

    private void write(HttpServletResponse response, HttpStatus status, String body) throws IOException {
        response.setStatus(status.value());
        response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        response.setCharacterEncoding("UTF-8");
        response.getWriter().write(body);
    }
}
