package kr.moondeuk.api.shared.auth;

import kr.moondeuk.api.member.domain.RefreshToken;
import kr.moondeuk.api.member.domain.repository.RefreshTokenRepository;
import kr.moondeuk.api.member.exception.InvalidRefreshTokenException;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import com.nimbusds.jose.jwk.source.ImmutableJWKSet;

import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TokenServiceTest {

    static final Duration ACCESS_TTL = Duration.ofMinutes(15);
    static final Duration REFRESH_TTL = Duration.ofDays(14);

    InMemoryRefreshTokenRepository refreshTokenRepository;
    NimbusJwtDecoder jwtDecoder;
    TokenService tokenService;

    @BeforeEach
    void setUp() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        KeyPair keyPair = generator.generateKeyPair();

        RSAKey rsaKey = new RSAKey.Builder((RSAPublicKey) keyPair.getPublic())
                .privateKey((RSAPrivateKey) keyPair.getPrivate())
                .keyID("test-key")
                .build();

        refreshTokenRepository = new InMemoryRefreshTokenRepository();
        jwtDecoder = NimbusJwtDecoder.withPublicKey((RSAPublicKey) keyPair.getPublic()).build();
        tokenService = new TokenService(
                new NimbusJwtEncoder(new ImmutableJWKSet<>(new JWKSet(rsaKey))),
                refreshTokenRepository,
                new AuthProperties(null, null, ACCESS_TTL, REFRESH_TTL, null));
    }

    @Nested
    class 액세스_토큰_발급 {

        @Test
        void 회원식별자를_subject로_담은_JWT를_발급한다() {
            // when
            String accessToken = tokenService.issueAccessToken("member-1");

            // then
            Jwt jwt = jwtDecoder.decode(accessToken);
            assertThat(jwt.getSubject()).isEqualTo("member-1");
        }

        @Test
        void 만료시각은_발급시각에_TTL을_더한_값이다() {
            // when
            String accessToken = tokenService.issueAccessToken("member-1");

            // then
            Jwt jwt = jwtDecoder.decode(accessToken);
            assertThat(jwt.getExpiresAt()).isEqualTo(jwt.getIssuedAt().plus(ACCESS_TTL));
        }
    }

    @Nested
    class 리프레시_토큰_발급 {

        @Test
        void 원문이_아닌_SHA256_해시만_저장소에_남긴다() {
            // when
            String rawToken = tokenService.issueRefreshToken("member-1");

            // then
            assertThat(refreshTokenRepository.findByTokenHash(rawToken)).isEmpty();
            Optional<RefreshToken> stored = refreshTokenRepository.findByTokenHash(sha256(rawToken));
            assertThat(stored).isPresent();
            assertThat(stored.get().getMemberId()).isEqualTo("member-1");
        }

        @Test
        void 만료시각은_리프레시_TTL_이후다() {
            // given
            Instant before = Instant.now();

            // when
            String rawToken = tokenService.issueRefreshToken("member-1");

            // then
            RefreshToken stored = refreshTokenRepository.findByTokenHash(sha256(rawToken)).orElseThrow();
            assertThat(stored.getExpiresAt()).isAfterOrEqualTo(before.plus(REFRESH_TTL));
        }

        @Test
        void 발급할_때마다_서로_다른_토큰이_나온다() {
            // when
            String first = tokenService.issueRefreshToken("member-1");
            String second = tokenService.issueRefreshToken("member-1");

            // then
            assertThat(first).isNotEqualTo(second);
        }
    }

    @Nested
    class 토큰_회전 {

        @Test
        void 유효한_리프레시_토큰이면_새_토큰_쌍을_발급한다() {
            // given
            String rawToken = tokenService.issueRefreshToken("member-1");

            // when
            TokenPair pair = tokenService.rotate(rawToken);

            // then
            assertThat(jwtDecoder.decode(pair.accessToken()).getSubject()).isEqualTo("member-1");
            assertThat(refreshTokenRepository.findByTokenHash(sha256(pair.refreshToken()))).isPresent();
        }

        @Test
        void 한번_회전에_쓴_토큰은_재사용할_수_없다() {
            // given
            String rawToken = tokenService.issueRefreshToken("member-1");
            tokenService.rotate(rawToken);

            // when & then
            assertThatThrownBy(() -> tokenService.rotate(rawToken))
                    .isInstanceOf(InvalidRefreshTokenException.class);
        }

        @Test
        void 만료된_토큰이면_InvalidRefreshTokenException을_던진다() {
            // given
            String rawToken = "expired-raw-token";
            refreshTokenRepository.save(
                    RefreshToken.issue(sha256(rawToken), "member-1", Instant.now().minusSeconds(1)));

            // when & then
            assertThatThrownBy(() -> tokenService.rotate(rawToken))
                    .isInstanceOf(InvalidRefreshTokenException.class);
        }

        @Test
        void 존재하지_않는_토큰이면_InvalidRefreshTokenException을_던진다() {
            // when & then
            assertThatThrownBy(() -> tokenService.rotate("unknown-token"))
                    .isInstanceOf(InvalidRefreshTokenException.class);
        }
    }

    @Nested
    class 토큰_폐기 {

        @Test
        void 폐기한_토큰으로는_회전할_수_없다() {
            // given
            String rawToken = tokenService.issueRefreshToken("member-1");

            // when
            tokenService.revoke(rawToken);

            // then
            assertThatThrownBy(() -> tokenService.rotate(rawToken))
                    .isInstanceOf(InvalidRefreshTokenException.class);
        }

        @Test
        void 존재하지_않는_토큰을_폐기해도_예외가_없다() {
            // when & then
            assertThatCode(() -> tokenService.revoke("unknown-token")).doesNotThrowAnyException();
        }
    }

    static String sha256(String raw) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return Base64.getUrlEncoder().withoutPadding()
                    .encodeToString(digest.digest(raw.getBytes()));
        } catch (Exception e) {
            throw new IllegalStateException(e);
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
