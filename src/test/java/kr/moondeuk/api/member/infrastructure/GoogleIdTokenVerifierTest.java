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

class GoogleIdTokenVerifierTest {

    static final String CLIENT_ID = "test-client-id.apps.googleusercontent.com";

    static HttpServer jwksServer;
    static RSAKey googleKey;
    static GoogleIdTokenVerifier verifier;

    @BeforeAll
    static void setUp() throws Exception {
        googleKey = new RSAKeyGenerator(2048).keyID("google-kid").generate();

        byte[] jwks = new JWKSet(googleKey.toPublicJWK()).toString().getBytes(StandardCharsets.UTF_8);
        jwksServer = HttpServer.create(new InetSocketAddress(0), 0);
        jwksServer.createContext("/jwks", exchange -> {
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, jwks.length);
            exchange.getResponseBody().write(jwks);
            exchange.close();
        });
        jwksServer.start();

        String jwkSetUri = "http://localhost:" + jwksServer.getAddress().getPort() + "/jwks";
        verifier = new GoogleIdTokenVerifier(new AuthProperties(
                new AuthProperties.GoogleProperties(List.of(CLIENT_ID), jwkSetUri),
                null, null, null, null));
    }

    @AfterAll
    static void tearDown() {
        jwksServer.stop(0);
    }

    @Nested
    class 유효한_토큰 {

        @Test
        void 구글_sub와_이메일을_반환한다() throws Exception {
            // given
            String idToken = signedToken(googleKey, claims().build());

            // when
            VerifiedIdToken verified = verifier.verify(idToken);

            // then
            assertThat(verified.subject()).isEqualTo("google-sub-1");
            assertThat(verified.email()).isEqualTo("user@example.com");
        }

        @Test
        void 스킴_없는_구버전_발급자도_허용한다() throws Exception {
            // given
            String idToken = signedToken(googleKey, claims().issuer("accounts.google.com").build());

            // when
            VerifiedIdToken verified = verifier.verify(idToken);

            // then
            assertThat(verified.subject()).isEqualTo("google-sub-1");
        }
    }

    @Nested
    class 검증_실패 {

        @Test
        void 다른_키로_서명된_토큰이면_InvalidIdTokenException을_던진다() throws Exception {
            // given
            RSAKey forgedKey = new RSAKeyGenerator(2048).keyID("google-kid").generate();
            String idToken = signedToken(forgedKey, claims().build());

            // when & then
            assertThatThrownBy(() -> verifier.verify(idToken))
                    .isInstanceOf(InvalidIdTokenException.class);
        }

        @Test
        void 발급자가_구글이_아니면_InvalidIdTokenException을_던진다() throws Exception {
            // given
            String idToken = signedToken(googleKey, claims().issuer("https://evil.example.com").build());

            // when & then
            assertThatThrownBy(() -> verifier.verify(idToken))
                    .isInstanceOf(InvalidIdTokenException.class);
        }

        @Test
        void 다른_앱에_발급된_토큰이면_InvalidIdTokenException을_던진다() throws Exception {
            // given
            String idToken = signedToken(googleKey, claims().audience("other-app-client-id").build());

            // when & then
            assertThatThrownBy(() -> verifier.verify(idToken))
                    .isInstanceOf(InvalidIdTokenException.class);
        }

        @Test
        void 이메일_미인증_계정이면_InvalidIdTokenException을_던진다() throws Exception {
            // given
            String idToken = signedToken(googleKey, claims().claim("email_verified", false).build());

            // when & then
            assertThatThrownBy(() -> verifier.verify(idToken))
                    .isInstanceOf(InvalidIdTokenException.class);
        }

        @Test
        void 만료된_토큰이면_InvalidIdTokenException을_던진다() throws Exception {
            // given
            String idToken = signedToken(googleKey, claims()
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
                .issuer("https://accounts.google.com")
                .audience(CLIENT_ID)
                .subject("google-sub-1")
                .claim("email", "user@example.com")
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
