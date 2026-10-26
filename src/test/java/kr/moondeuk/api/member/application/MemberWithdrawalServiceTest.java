package kr.moondeuk.api.member.application;

import kr.moondeuk.api.member.domain.AppleCredential;
import kr.moondeuk.api.member.domain.Email;
import kr.moondeuk.api.member.domain.LoginProvider;
import kr.moondeuk.api.member.domain.Member;
import kr.moondeuk.api.member.domain.RefreshToken;
import kr.moondeuk.api.member.domain.repository.MemberRepository;
import kr.moondeuk.api.member.domain.repository.RefreshTokenRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

class MemberWithdrawalServiceTest {

    InMemoryMemberRepository memberRepository;
    AuthServiceTest.FakeAppleAuthClient appleAuthClient;
    AuthServiceTest.InMemoryAppleCredentialRepository appleCredentialRepository;
    MemberWithdrawalService withdrawalService;

    @BeforeEach
    void setUp() {
        memberRepository = new InMemoryMemberRepository();
        appleAuthClient = new AuthServiceTest.FakeAppleAuthClient();
        appleCredentialRepository = new AuthServiceTest.InMemoryAppleCredentialRepository();
        withdrawalService = new MemberWithdrawalService(
                memberRepository, new InMemoryRefreshTokenRepository(),
                appleCredentialRepository, appleAuthClient);
    }

    @Test
    void 애플_refresh_token이_보관된_회원이_탈퇴하면_revoke하고_토큰을_지운다() {
        Member member = memberRepository.save(
                Member.register(LoginProvider.APPLE, "apple-sub-1", new Email("user@example.com")));
        appleCredentialRepository.save(
                AppleCredential.archive(member.getMemberId(), "apple-refresh-token", "kr.moondeuk.signin"));

        withdrawalService.withdraw(member.getMemberId());

        assertThat(appleAuthClient.revokedTokens).containsExactly("apple-refresh-token");
        assertThat(appleAuthClient.revokedClientIds).containsExactly("kr.moondeuk.signin");
        assertThat(appleCredentialRepository.findByMemberId(member.getMemberId())).isEmpty();
        assertThat(member.isWithdrawn()).isTrue();
    }

    @Test
    void 보관된_토큰이_없으면_revoke를_시도하지_않는다() {
        Member member = memberRepository.save(
                Member.register(LoginProvider.GOOGLE, "google-sub-1", new Email("user@example.com")));

        withdrawalService.withdraw(member.getMemberId());

        assertThat(appleAuthClient.revokedTokens).isEmpty();
        assertThat(member.isWithdrawn()).isTrue();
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

    static class InMemoryRefreshTokenRepository implements RefreshTokenRepository {

        private final Map<String, RefreshToken> store = new HashMap<>();

        @Override
        public Optional<RefreshToken> findByTokenHash(String tokenHash) {
            return Optional.ofNullable(store.get(tokenHash));
        }

        @Override
        public RefreshToken save(RefreshToken refreshToken) {
            store.put(refreshToken.getTokenHash(), refreshToken);
            return refreshToken;
        }

        @Override
        public void delete(RefreshToken refreshToken) {
            store.remove(refreshToken.getTokenHash());
        }

        @Override
        public void deleteAllByMemberId(String memberId) {
            store.values().removeIf(token -> memberId.equals(token.getMemberId()));
        }
    }
}
