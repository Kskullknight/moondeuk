package kr.moondeuk.api.member.application;

import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.source.ImmutableJWKSet;
import kr.moondeuk.api.member.application.dto.LoginResult;
import kr.moondeuk.api.member.application.dto.VerifiedIdToken;
import kr.moondeuk.api.member.domain.AppleCredential;
import kr.moondeuk.api.member.domain.Email;
import kr.moondeuk.api.member.domain.LoginProvider;
import kr.moondeuk.api.member.domain.Member;
import kr.moondeuk.api.member.domain.RefreshToken;
import kr.moondeuk.api.member.domain.repository.AppleCredentialRepository;
import kr.moondeuk.api.member.domain.repository.MemberRepository;
import kr.moondeuk.api.member.domain.repository.RefreshTokenRepository;
import kr.moondeuk.api.member.exception.TermsAgreementRequiredException;
import kr.moondeuk.api.member.exception.UnsupportedLoginProviderException;
import org.springframework.context.ApplicationEventPublisher;
import kr.moondeuk.api.shared.auth.AuthProperties;
import kr.moondeuk.api.shared.auth.TokenService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;

import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AuthServiceTest {

    InMemoryMemberRepository memberRepository;
    NimbusJwtDecoder jwtDecoder;
    AuthService authService;
    List<Object> publishedEvents;
    TokenService tokenService;
    FakeAppleAuthClient appleAuthClient;
    InMemoryAppleCredentialRepository appleCredentialRepository;

    @BeforeEach
    void setUp() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        KeyPair keyPair = generator.generateKeyPair();
        RSAKey rsaKey = new RSAKey.Builder((RSAPublicKey) keyPair.getPublic())
                .privateKey((RSAPrivateKey) keyPair.getPrivate())
                .keyID("test-key")
                .build();

        memberRepository = new InMemoryMemberRepository();
        jwtDecoder = NimbusJwtDecoder.withPublicKey((RSAPublicKey) keyPair.getPublic()).build();
        tokenService = new TokenService(
                new NimbusJwtEncoder(new ImmutableJWKSet<>(new JWKSet(rsaKey))),
                new InMemoryRefreshTokenRepository(),
                new AuthProperties(null, null, Duration.ofMinutes(15), Duration.ofDays(14), null));

        StubGoogleVerifier googleVerifier = new StubGoogleVerifier(
                new VerifiedIdToken("google-sub-1", "user@example.com"));
        publishedEvents = new ArrayList<>();
        ApplicationEventPublisher eventPublisher = publishedEvents::add;
        appleAuthClient = new FakeAppleAuthClient();
        appleCredentialRepository = new InMemoryAppleCredentialRepository();
        authService = new AuthService(List.of(googleVerifier), memberRepository, tokenService,
                eventPublisher, appleAuthClient, appleCredentialRepository, "2026-08-05");
    }

    @Nested
    class 로그인 {

        @Test
        void 현재_약관에_동의한_신규_사용자는_가입되고_토큰_쌍이_발급된다() {
            // when
            LoginResult result = authService.login(LoginProvider.GOOGLE, "valid-id-token", "2026-08-05");

            // then
            Member member = memberRepository
                    .findByProviderAndExternalSubject(LoginProvider.GOOGLE, "google-sub-1")
                    .orElseThrow();
            assertThat(member.getEmail()).isEqualTo(new Email("user@example.com"));
            assertThat(result.onboardCompleted()).isFalse();
            assertThat(jwtDecoder.decode(result.accessToken()).getSubject())
                    .isEqualTo(member.getMemberId());
            assertThat(result.refreshToken()).isNotBlank();
            assertThat(result.deleted()).isFalse();
            assertThat(result.termsAgreed()).isTrue();
        }

        @Test
        void 가입과_동시에_약관_동의가_기록된다() {
            // when
            authService.login(LoginProvider.GOOGLE, "valid-id-token", "2026-08-05");

            // then
            Member member = memberRepository
                    .findByProviderAndExternalSubject(LoginProvider.GOOGLE, "google-sub-1")
                    .orElseThrow();
            assertThat(member.hasAgreedTo("2026-08-05")).isTrue();
            assertThat(member.getTermsAgreedAt()).isNotNull();
        }

        @Test
        void 신규_사용자가_약관_버전_없이_로그인하면_회원을_만들지_않는다() {
            // when & then
            assertThatThrownBy(() -> authService.login(LoginProvider.GOOGLE, "valid-id-token", null))
                    .isInstanceOf(TermsAgreementRequiredException.class);
            assertThat(memberRepository.count()).isZero();
            assertThat(publishedEvents).isEmpty();
        }

        @Test
        void 신규_사용자가_구버전_약관으로_로그인하면_현재_버전을_담아_거부한다() {
            // when & then
            assertThatThrownBy(() -> authService.login(LoginProvider.GOOGLE, "valid-id-token", "2025-12-01"))
                    .isInstanceOf(TermsAgreementRequiredException.class)
                    .extracting("currentVersion").isEqualTo("2026-08-05");
            assertThat(memberRepository.count()).isZero();
        }

        @Test
        void 기존_회원_로그인은_agreedTermsVersion을_무시한다() {
            // given — 정책 이전 가입자(미동의 회원)
            memberRepository.save(
                    Member.register(LoginProvider.GOOGLE, "google-sub-1", new Email("user@example.com")));

            // when — 엉뚱한 버전을 보내도 로그인되고 동의로 처리되지 않는다
            LoginResult result = authService.login(LoginProvider.GOOGLE, "valid-id-token", "2025-12-01");

            // then
            assertThat(result.termsAgreed()).isFalse();
            assertThat(memberRepository.count()).isEqualTo(1);
        }

        @Test
        void 약관에_동의한_회원이_재로그인하면_termsAgreed가_참이다() {
            // given
            Member member = memberRepository.save(
                    Member.register(LoginProvider.GOOGLE, "google-sub-1", new Email("user@example.com")));
            member.agreeToTerms("2026-08-05");

            // when
            LoginResult result = authService.login(LoginProvider.GOOGLE, "valid-id-token", null);

            // then
            assertThat(result.termsAgreed()).isTrue();
        }

        @Test
        void 구버전_약관에만_동의한_회원은_termsAgreed가_거짓이다() {
            // given
            Member member = memberRepository.save(
                    Member.register(LoginProvider.GOOGLE, "google-sub-1", new Email("user@example.com")));
            member.agreeToTerms("2025-12-01");

            // when
            LoginResult result = authService.login(LoginProvider.GOOGLE, "valid-id-token", null);

            // then — 버전 개정 시 재동의를 유도한다
            assertThat(result.termsAgreed()).isFalse();
        }

        @Test
        void 처음_로그인하면_가입_이벤트가_발행된다() {
            // when — 예시 폴더 시드(DEV-394) 등 가입 1회성 초기화가 이 이벤트를 구독한다
            authService.login(LoginProvider.GOOGLE, "valid-id-token", "2026-08-05");

            // then
            Member member = memberRepository
                    .findByProviderAndExternalSubject(LoginProvider.GOOGLE, "google-sub-1")
                    .orElseThrow();
            assertThat(publishedEvents)
                    .containsExactly(new MemberRegisteredEvent(member.getMemberId()));
        }

        @Test
        void 재로그인에서는_가입_이벤트가_발행되지_않는다() {
            // given
            authService.login(LoginProvider.GOOGLE, "valid-id-token", "2026-08-05");
            publishedEvents.clear();

            // when
            authService.login(LoginProvider.GOOGLE, "valid-id-token", null);

            // then — 재시드 방지(DEV-394): 이벤트는 신규 가입에서만
            assertThat(publishedEvents).isEmpty();
        }

        @Test
        void 기존_회원이_다시_로그인하면_새_회원을_만들지_않는다() {
            // given
            LoginResult first = authService.login(LoginProvider.GOOGLE, "valid-id-token", "2026-08-05");

            // when
            LoginResult second = authService.login(LoginProvider.GOOGLE, "valid-id-token", "2026-08-05");

            // then
            assertThat(memberRepository.count()).isEqualTo(1);
            assertThat(jwtDecoder.decode(second.accessToken()).getSubject())
                    .isEqualTo(jwtDecoder.decode(first.accessToken()).getSubject());
        }

        @Test
        void 구글_계정_이메일이_바뀌었으면_갱신한다() {
            // given
            Member existing = memberRepository.save(
                    Member.register(LoginProvider.GOOGLE, "google-sub-1", new Email("old@example.com")));

            // when
            authService.login(LoginProvider.GOOGLE, "valid-id-token", null);

            // then
            assertThat(existing.getEmail()).isEqualTo(new Email("user@example.com"));
        }

        @Test
        void 검증기가_없는_프로바이더면_UnsupportedLoginProviderException을_던진다() {
            // when & then
            assertThatThrownBy(() -> authService.login(LoginProvider.APPLE, "apple-id-token", "2026-08-05"))
                    .isInstanceOf(UnsupportedLoginProviderException.class);
        }
    }

    @Nested
    class 애플_토큰_보관 {

        StubAppleVerifier appleVerifier = new StubAppleVerifier(
                new VerifiedIdToken("apple-sub-1", "user@example.com", "kr.moondeuk.app"));

        AuthService appleAuthService() {
            return new AuthService(
                    List.of(appleVerifier),
                    memberRepository, tokenService, publishedEvents::add, appleAuthClient,
                    appleCredentialRepository, "2026-08-05");
        }

        String storedToken() {
            Member member = memberRepository
                    .findByProviderAndExternalSubject(LoginProvider.APPLE, "apple-sub-1")
                    .orElseThrow();
            return appleCredentialRepository.findByMemberId(member.getMemberId())
                    .map(AppleCredential::getRefreshToken)
                    .orElse(null);
        }

        @Test
        void 애플_로그인에_authorizationCode가_오면_refresh_token을_교환해_저장한다() {
            appleAuthClient.refreshTokenToReturn = "apple-refresh-token";

            appleAuthService().login(LoginProvider.APPLE, "apple-id-token", "2026-08-05", "auth-code-123");

            assertThat(storedToken()).isEqualTo("apple-refresh-token");
            assertThat(appleAuthClient.exchangedCodes).containsExactly("auth-code-123");
        }

        @Test
        void 토큰이_발급된_client_id로_교환하고_함께_보관한다() {
            // 웹 로그인(Android) 코드는 서비스 ID 로만 교환된다 (DEV-677)
            appleVerifier = new StubAppleVerifier(
                    new VerifiedIdToken("apple-sub-1", "user@example.com", "kr.moondeuk.signin"));
            appleAuthClient.refreshTokenToReturn = "apple-refresh-token";

            appleAuthService().login(LoginProvider.APPLE, "apple-id-token", "2026-08-05", "auth-code-123", "raw-nonce");

            assertThat(appleAuthClient.exchangedClientIds).containsExactly("kr.moondeuk.signin");
            Member member = memberRepository
                    .findByProviderAndExternalSubject(LoginProvider.APPLE, "apple-sub-1")
                    .orElseThrow();
            assertThat(appleCredentialRepository.findByMemberId(member.getMemberId()))
                    .map(AppleCredential::getClientId)
                    .contains("kr.moondeuk.signin");
        }

        @Test
        void nonce를_검증기에_넘긴다() {
            appleAuthService().login(LoginProvider.APPLE, "apple-id-token", "2026-08-05", null, "raw-nonce");

            assertThat(appleVerifier.receivedNonce).isEqualTo("raw-nonce");
        }

        @Test
        void 재로그인하면_보관된_refresh_token이_새_토큰으로_교체된다() {
            appleAuthClient.refreshTokenToReturn = "old-refresh-token";
            appleAuthService().login(LoginProvider.APPLE, "apple-id-token", "2026-08-05", "auth-code-1");

            appleAuthClient.refreshTokenToReturn = "new-refresh-token";
            appleAuthService().login(LoginProvider.APPLE, "apple-id-token", null, "auth-code-2");

            assertThat(storedToken()).isEqualTo("new-refresh-token");
            assertThat(appleCredentialRepository.count()).isEqualTo(1);
        }

        @Test
        void 교환이_실패해도_로그인은_성공한다() {
            appleAuthClient.refreshTokenToReturn = null;

            LoginResult result = appleAuthService()
                    .login(LoginProvider.APPLE, "apple-id-token", "2026-08-05", "auth-code-123");

            assertThat(result.accessToken()).isNotBlank();
            assertThat(storedToken()).isNull();
        }

        @Test
        void authorizationCode가_없으면_교환을_시도하지_않는다() {
            appleAuthService().login(LoginProvider.APPLE, "apple-id-token", "2026-08-05", null);

            assertThat(appleAuthClient.exchangedCodes).isEmpty();
        }

        @Test
        void 구글_로그인은_교환을_시도하지_않는다() {
            authService.login(LoginProvider.GOOGLE, "valid-id-token", "2026-08-05");

            assertThat(appleAuthClient.exchangedCodes).isEmpty();
        }
    }

    static class FakeAppleAuthClient implements AppleAuthClient {

        String refreshTokenToReturn;
        List<String> exchangedCodes = new ArrayList<>();
        List<String> exchangedClientIds = new ArrayList<>();
        List<String> revokedTokens = new ArrayList<>();
        List<String> revokedClientIds = new ArrayList<>();

        @Override
        public Optional<String> exchangeRefreshToken(String authorizationCode, String clientId) {
            exchangedCodes.add(authorizationCode);
            exchangedClientIds.add(clientId);
            return Optional.ofNullable(refreshTokenToReturn);
        }

        @Override
        public void revoke(String refreshToken, String clientId) {
            revokedTokens.add(refreshToken);
            revokedClientIds.add(clientId);
        }
    }

    static class StubAppleVerifier implements IdTokenVerifier {

        private final VerifiedIdToken result;
        String receivedNonce;

        StubAppleVerifier(VerifiedIdToken result) {
            this.result = result;
        }

        @Override
        public LoginProvider provider() {
            return LoginProvider.APPLE;
        }

        @Override
        public VerifiedIdToken verify(String idToken) {
            return result;
        }

        @Override
        public VerifiedIdToken verify(String idToken, String rawNonce) {
            receivedNonce = rawNonce;
            return result;
        }
    }

    static class StubGoogleVerifier implements IdTokenVerifier {

        private final VerifiedIdToken result;

        StubGoogleVerifier(VerifiedIdToken result) {
            this.result = result;
        }

        @Override
        public LoginProvider provider() {
            return LoginProvider.GOOGLE;
        }

        @Override
        public VerifiedIdToken verify(String idToken) {
            return result;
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

        int count() {
            return store.size();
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

    static class InMemoryAppleCredentialRepository implements AppleCredentialRepository {

        private final Map<String, AppleCredential> store = new HashMap<>();

        @Override
        public Optional<AppleCredential> findByMemberId(String memberId) {
            return Optional.ofNullable(store.get(memberId));
        }

        @Override
        public AppleCredential save(AppleCredential appleCredential) {
            store.put(appleCredential.getMemberId(), appleCredential);
            return appleCredential;
        }

        @Override
        public void deleteByMemberId(String memberId) {
            store.remove(memberId);
        }

        int count() {
            return store.size();
        }
    }
}
