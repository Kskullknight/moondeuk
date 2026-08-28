package kr.moondeuk.api.member.infrastructure;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpServer;
import kr.moondeuk.api.member.application.dto.VerifiedIdToken;
import kr.moondeuk.api.member.exception.InvalidIdTokenException;
import kr.moondeuk.api.shared.auth.AuthProperties;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AppleIdTokenVerifierTest {

    static final String BUNDLE_ID = "com.moondeuk.app";

    static HttpServer jwksServer;
    static RSAKey appleKey;
    static AppleIdTokenVerifier verifier;

    @BeforeAll
    static void setUp() throws Exception {
        appleKey = new RSAKeyGenerator(2048).keyID("apple-kid").generate();

        byte[] jwks = new JWKSet(appleKey.toPublicJWK()).toString().getBytes(StandardCharsets.UTF_8);
        jwksServer = HttpServer.create(new InetSocketAddress(0), 0);
        jwksServer.createContext("/jwks", exchange -> {
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, jwks.length);
            exchange.getResponseBody().write(jwks);
            exchange.close();
        });
        jwksServer.start();

        String jwkSetUri = "http://localhost:" + jwksServer.getAddress().getPort() + "/jwks";
        verifier = new AppleIdTokenVerifier(new AuthProperties(
                null, new AuthProperties.AppleProperties(List.of(BUNDLE_ID), jwkSetUri, null),
                null, null, null));
    }

    @AfterAll
    static void tearDown() {
        jwksServer.stop(0);
    }

    @Nested
    class 유효한_토큰 {

        @Test
        void 애플_sub와_이메일을_반환한다() throws Exception {
            // given
            String idToken = signedToken(appleKey, claims().build());

            // when
            VerifiedIdToken verified = verifier.verify(idToken);

            // then
            assertThat(verified.subject()).isEqualTo("apple-sub-1");
            assertThat(verified.email()).isEqualTo("user@privaterelay.appleid.com");
        }

        @Test
        void 문자열_true인_email_verified도_허용한다() throws Exception {
            // 애플은 email_verified를 boolean이 아닌 "true" 문자열로 보내는 경우가 있다
            // given
            String idToken = signedToken(appleKey, claims().claim("email_verified", "true").build());

            // when
            VerifiedIdToken verified = verifier.verify(idToken);

            // then
            assertThat(verified.subject()).isEqualTo("apple-sub-1");
        }
    }

    @Nested
    class 검증_실패 {

        @Test
        void 다른_키로_서명된_토큰이면_InvalidIdTokenException을_던진다() throws Exception {
            // given
            RSAKey forgedKey = new RSAKeyGenerator(2048).keyID("apple-kid").generate();
            String idToken = signedToken(forgedKey, claims().build());

            // when & then
            assertThatThrownBy(() -> verifier.verify(idToken))
                    .isInstanceOf(InvalidIdTokenException.class);
        }

        @Test
        void 발급자가_애플이_아니면_InvalidIdTokenException을_던진다() throws Exception {
            // given
            String idToken = signedToken(appleKey, claims().issuer("https://evil.example.com").build());

            // when & then
            assertThatThrownBy(() -> verifier.verify(idToken))
                    .isInstanceOf(InvalidIdTokenException.class);
        }

        @Test
        void 다른_앱에_발급된_토큰이면_InvalidIdTokenException을_던진다() throws Exception {
            // given
            String idToken = signedToken(appleKey, claims().audience("com.other.app").build());

            // when & then
            assertThatThrownBy(() -> verifier.verify(idToken))
                    .isInstanceOf(InvalidIdTokenException.class);
        }

        @Test
        void 이메일_클레임이_없으면_InvalidIdTokenException을_던진다() throws Exception {
            // 회원 식별 후 이메일 저장이 필수 계약 — email 스코프 없이 발급된 토큰은 거부한다
            // given
            String idToken = signedToken(appleKey, new JWTClaimsSet.Builder()
                    .issuer("https://appleid.apple.com")
                    .audience(BUNDLE_ID)
                    .subject("apple-sub-1")
                    .issueTime(Date.from(Instant.now()))
                    .expirationTime(Date.from(Instant.now().plusSeconds(3600)))
                    .build());

            // when & then
            assertThatThrownBy(() -> verifier.verify(idToken))
                    .isInstanceOf(InvalidIdTokenException.class);
        }

        @Test
        void 이메일_미인증이면_InvalidIdTokenException을_던진다() throws Exception {
            // given
            String idToken = signedToken(appleKey, claims().claim("email_verified", "false").build());

            // when & then
            assertThatThrownBy(() -> verifier.verify(idToken))
                    .isInstanceOf(InvalidIdTokenException.class);
        }

        @Test
        void 만료된_토큰이면_InvalidIdTokenException을_던진다() throws Exception {
            // given
            String idToken = signedToken(appleKey, claims()
                    .expirationTime(Date.from(Instant.now().minusSeconds(3600)))
                    .build());

            // when & then
            assertThatThrownBy(() -> verifier.verify(idToken))
                    .isInstanceOf(InvalidIdTokenException.class);
        }

        @Test
        void JWT_형식이_아니면_InvalidIdTokenException을_던진다() {
            // when & then
            assertThatThrownBy(() -> verifier.verify("not-a-jwt"))
                    .isInstanceOf(InvalidIdTokenException.class);
        }
    }

    static JWTClaimsSet.Builder claims() {
        Instant now = Instant.now();
        return new JWTClaimsSet.Builder()
                .issuer("https://appleid.apple.com")
                .audience(BUNDLE_ID)
                .subject("apple-sub-1")
                .claim("email", "user@privaterelay.appleid.com")
                .claim("email_verified", true)
                .issueTime(Date.from(now))
                .expirationTime(Date.from(now.plusSeconds(3600)));
    }

    static String signedToken(RSAKey key, JWTClaimsSet claims) throws Exception {
        SignedJWT jwt = new SignedJWT(
                new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(key.getKeyID()).build(),
                claims);
        jwt.sign(new RSASSASigner(key));
        return jwt.serialize();
    }
}
