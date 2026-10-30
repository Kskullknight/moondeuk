package kr.moondeuk.api.member.infrastructure;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.ECDSASigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import kr.moondeuk.api.shared.auth.AuthProperties;
import org.springframework.stereotype.Component;

import java.security.KeyFactory;
import java.security.NoSuchAlgorithmException;
import java.security.PrivateKey;
import java.security.spec.InvalidKeySpecException;
import java.security.spec.PKCS8EncodedKeySpec;
import java.time.Instant;
import java.util.Base64;
import java.util.Date;
import java.util.List;

// 애플 토큰 교환·revoke 호출에 쓰는 client_secret(ES256 JWT) 서명기.
// 키는 개발자 포털의 Sign in with Apple 키(.p8)이며 호출 시점마다 짧은 만료로 발급한다.
// sub 는 호출하는 client_id — 웹 서비스 ID 는 대표 App ID 에 묶여 있어 같은 키로 서명한다 (DEV-677).
@Component
public class AppleClientSecretGenerator {

    private static final String APPLE_AUDIENCE = "https://appleid.apple.com";
    private static final java.time.Duration EXPIRY = java.time.Duration.ofMinutes(5);

    private final AuthProperties.AppleProperties apple;

    public AppleClientSecretGenerator(AuthProperties properties) {
        this.apple = properties.apple();
    }

    public String generate(String clientId) {
        AuthProperties.AppleRevokeProperties revoke = apple.revoke();
        Instant now = Instant.now();
        JWTClaimsSet claims = new JWTClaimsSet.Builder()
                .issuer(revoke.teamId())
                .subject(clientId)
                .audience(List.of(APPLE_AUDIENCE))
                .issueTime(Date.from(now))
                .expirationTime(Date.from(now.plus(EXPIRY)))
                .build();
        SignedJWT jwt = new SignedJWT(
                new JWSHeader.Builder(JWSAlgorithm.ES256).keyID(revoke.keyId()).build(), claims);
        try {
            jwt.sign(new ECDSASigner(parsePrivateKey(revoke.privateKey()), com.nimbusds.jose.jwk.Curve.P_256));
        } catch (JOSEException e) {
            throw new IllegalStateException("애플 client_secret 서명 실패", e);
        }
        return jwt.serialize();
    }

    private PrivateKey parsePrivateKey(String pem) {
        String base64 = pem
                .replace("-----BEGIN PRIVATE KEY-----", "")
                .replace("-----END PRIVATE KEY-----", "")
                .replaceAll("\\s", "");
        try {
            return KeyFactory.getInstance("EC")
                    .generatePrivate(new PKCS8EncodedKeySpec(Base64.getDecoder().decode(base64)));
        } catch (NoSuchAlgorithmException | InvalidKeySpecException e) {
            throw new IllegalStateException("애플 Sign in with Apple 키(.p8) 파싱 실패", e);
        }
    }
}
