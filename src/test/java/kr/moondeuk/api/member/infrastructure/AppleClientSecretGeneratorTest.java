package kr.moondeuk.api.member.infrastructure;

import com.nimbusds.jose.JWSVerifier;
import com.nimbusds.jose.crypto.ECDSAVerifier;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import kr.moondeuk.api.shared.auth.AuthProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.util.Base64;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class AppleClientSecretGeneratorTest {

    static final String BUNDLE_ID = "kr.moondeuk.app";
    static final String TEAM_ID = "TEAM123456";
    static final String KEY_ID = "KEY1234567";

    ECPublicKey publicKey;
    AppleClientSecretGenerator generator;

    @BeforeEach
    void setUp() throws Exception {
        KeyPairGenerator keyGen = KeyPairGenerator.getInstance("EC");
        keyGen.initialize(new ECGenParameterSpec("secp256r1"));
        KeyPair keyPair = keyGen.generateKeyPair();
        publicKey = (ECPublicKey) keyPair.getPublic();

        String pem = "-----BEGIN PRIVATE KEY-----\n"
                + Base64.getMimeEncoder(64, "\n".getBytes()).encodeToString(keyPair.getPrivate().getEncoded())
                + "\n-----END PRIVATE KEY-----";

        generator = new AppleClientSecretGenerator(new AuthProperties(
                null,
                new AuthProperties.AppleProperties(
                        List.of(BUNDLE_ID), null, null,
                        new AuthProperties.AppleRevokeProperties(TEAM_ID, KEY_ID, pem)),
                null, null, null));
    }

    @Test
    void 애플이_요구하는_클레임과_ES256_서명으로_client_secret을_만든다() throws Exception {
        SignedJWT jwt = SignedJWT.parse(generator.generate(BUNDLE_ID));

        JWSVerifier verifier = new ECDSAVerifier(publicKey);
        assertThat(jwt.verify(verifier)).isTrue();

        assertThat(jwt.getHeader().getKeyID()).isEqualTo(KEY_ID);
        JWTClaimsSet claims = jwt.getJWTClaimsSet();
        assertThat(claims.getIssuer()).isEqualTo(TEAM_ID);
        assertThat(claims.getSubject()).isEqualTo(BUNDLE_ID);
        assertThat(claims.getAudience()).containsExactly("https://appleid.apple.com");
        assertThat(claims.getExpirationTime()).isAfter(new java.util.Date());
    }

    @Test
    void 웹_서비스_ID로_부르면_sub가_서비스_ID다() throws Exception {
        // 웹 로그인 코드 교환·revoke 는 서비스 ID 가 client_id 다 — client_secret 의 sub 도 같아야 한다 (DEV-677)
        SignedJWT jwt = SignedJWT.parse(generator.generate("kr.moondeuk.signin"));

        assertThat(jwt.verify(new ECDSAVerifier(publicKey))).isTrue();
        assertThat(jwt.getJWTClaimsSet().getSubject()).isEqualTo("kr.moondeuk.signin");
    }
}
