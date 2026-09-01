package kr.moondeuk.api.shared.auth;

import kr.moondeuk.api.member.domain.Email;
import kr.moondeuk.api.member.domain.LoginProvider;
import kr.moondeuk.api.member.domain.Member;
import kr.moondeuk.api.member.domain.repository.MemberRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

class MemberAccessFilterTest {

    private static final String CURRENT_VERSION = "2026-08-05";
    private static final String OLD_VERSION = "2025-12-01";

    InMemoryMemberRepository memberRepository;

    @BeforeEach
    void setUp() {
        memberRepository = new InMemoryMemberRepository();
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    private MemberAccessFilter filter(boolean enforceCurrentVersion) {
        return new MemberAccessFilter(memberRepository, CURRENT_VERSION, enforceCurrentVersion);
    }

    private Member 회원_저장() {
        return memberRepository.save(
                Member.register(LoginProvider.GOOGLE, "google-sub-1", new Email("user@example.com")));
    }

    private void 인증(String memberId) {
        Jwt jwt = Jwt.withTokenValue("token")
                .header("alg", "RS256")
                .subject(memberId)
                .build();
        SecurityContextHolder.getContext().setAuthentication(new JwtAuthenticationToken(jwt));
    }

    private MockHttpServletRequest request(String method, String uri) {
        MockHttpServletRequest request = new MockHttpServletRequest(method, uri);
        request.setRequestURI(uri);
        return request;
    }

    @Nested
    class 약관_미동의_차단 {

        @Test
        void 미동의_회원의_일반_API_요청은_403_TERMS_NOT_AGREED로_차단된다() throws Exception {
            // given
            Member member = 회원_저장();
            인증(member.getMemberId());
            MockHttpServletResponse response = new MockHttpServletResponse();
            MockFilterChain chain = new MockFilterChain();

            // when
            filter(false).doFilter(request("GET", "/api/quiz-folders"), response, chain);

            // then
            assertThat(response.getStatus()).isEqualTo(403);
            assertThat(response.getContentAsString()).contains("TERMS_NOT_AGREED");
            assertThat(chain.getRequest()).isNull();
        }

        @Test
        void 동의한_회원은_통과한다() throws Exception {
            // given
            Member member = 회원_저장();
            member.agreeToTerms(CURRENT_VERSION);
            인증(member.getMemberId());
            MockHttpServletResponse response = new MockHttpServletResponse();
            MockFilterChain chain = new MockFilterChain();

            // when
            filter(false).doFilter(request("GET", "/api/quiz-folders"), response, chain);

            // then
            assertThat(chain.getRequest()).isNotNull();
        }

        @Test
        void 탈퇴한_회원은_약관보다_먼저_401_MEMBER_WITHDRAWN으로_차단된다() throws Exception {
            // given — 탈퇴·미동의가 겹치면 탈퇴 차단이 우선한다
            Member member = 회원_저장();
            member.withdraw();
            인증(member.getMemberId());
            MockHttpServletResponse response = new MockHttpServletResponse();
            MockFilterChain chain = new MockFilterChain();

            // when
            filter(false).doFilter(request("GET", "/api/quiz-folders"), response, chain);

            // then
            assertThat(response.getStatus()).isEqualTo(401);
            assertThat(response.getContentAsString()).contains("MEMBER_WITHDRAWN");
            assertThat(chain.getRequest()).isNull();
        }
    }

    @Nested
    class 약관_검사_제외_경로 {

        @Test
        void 미동의_회원도_약관_경로는_통과한다() throws Exception {
            // given
            Member member = 회원_저장();
            인증(member.getMemberId());
            MockHttpServletResponse response = new MockHttpServletResponse();
            MockFilterChain chain = new MockFilterChain();

            // when
            filter(false).doFilter(request("POST", "/api/members/me/terms/agree"), response, chain);

            // then
            assertThat(chain.getRequest()).isNotNull();
        }

        @Test
        void 미동의_회원도_탈퇴는_통과한다() throws Exception {
            // given — 계정 자기결정권: 동의 없이도 계정을 지울 수 있어야 한다
            Member member = 회원_저장();
            인증(member.getMemberId());
            MockHttpServletResponse response = new MockHttpServletResponse();
            MockFilterChain chain = new MockFilterChain();

            // when
            filter(false).doFilter(request("DELETE", "/api/members/me"), response, chain);

            // then
            assertThat(chain.getRequest()).isNotNull();
        }

        @Test
        void 미동의_회원도_복구는_통과한다() throws Exception {
            // given
            Member member = 회원_저장();
            member.withdraw();
            인증(member.getMemberId());
            MockHttpServletResponse response = new MockHttpServletResponse();
            MockFilterChain chain = new MockFilterChain();

            // when
            filter(false).doFilter(request("PATCH", "/api/members/me/restore"), response, chain);

            // then
            assertThat(chain.getRequest()).isNotNull();
        }
    }

    @Nested
    class 버전_강제_모드 {

        @Test
        void 강제_모드가_꺼져_있으면_구버전_동의자도_통과한다() throws Exception {
            // given — 버전 개정 재동의는 로그인 응답 분기로만 유도한다
            Member member = 회원_저장();
            member.agreeToTerms(OLD_VERSION);
            인증(member.getMemberId());
            MockHttpServletResponse response = new MockHttpServletResponse();
            MockFilterChain chain = new MockFilterChain();

            // when
            filter(false).doFilter(request("GET", "/api/quiz-folders"), response, chain);

            // then
            assertThat(chain.getRequest()).isNotNull();
        }

        @Test
        void 강제_모드가_켜져_있으면_구버전_동의자도_403으로_차단된다() throws Exception {
            // given
            Member member = 회원_저장();
            member.agreeToTerms(OLD_VERSION);
            인증(member.getMemberId());
            MockHttpServletResponse response = new MockHttpServletResponse();
            MockFilterChain chain = new MockFilterChain();

            // when
            filter(true).doFilter(request("GET", "/api/quiz-folders"), response, chain);

            // then
            assertThat(response.getStatus()).isEqualTo(403);
            assertThat(response.getContentAsString()).contains("TERMS_NOT_AGREED");
        }
    }

    static class InMemoryMemberRepository implements MemberRepository {

        private final List<Member> store = new ArrayList<>();

        @Override
        public Optional<Member> findByProviderAndExternalSubject(LoginProvider provider, String externalSubject) {
            return store.stream()
                    .filter(m -> m.getProvider() == provider && m.getExternalSubject().equals(externalSubject))
                    .findFirst();
        }

        @Override
        public Optional<Member> findById(String memberId) {
            return store.stream()
                    .filter(m -> m.getMemberId().equals(memberId))
                    .findFirst();
        }

        @Override
        public Member save(Member member) {
            store.remove(member);
            store.add(member);
            return member;
        }
    }
}
