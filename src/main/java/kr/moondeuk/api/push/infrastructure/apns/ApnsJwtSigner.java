package kr.moondeuk.api.push.infrastructure.apns;

import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.spec.PKCS8EncodedKeySpec;
import java.time.Instant;
import java.util.Base64;

/**
 * APNs provider 토큰(ES256 JWT) 서명 — .p8 키로 서명하고 50분 캐시한다
 * (Apple 권장: 20분~60분 사이 재발급). 외부 JWT 라이브러리 없이 java.security 로 처리.
 */
class ApnsJwtSigner {

    private static final long TTL_SECONDS = 50 * 60;

    private final PrivateKey privateKey;
    private final String keyId;
    private final String teamId;

    private volatile String cachedJwt = "";
    private volatile long issuedAtEpoch = 0;

    ApnsJwtSigner(String keyP8Pem, String keyId, String teamId) {
        this.privateKey = parseKey(keyP8Pem);
        this.keyId = keyId;
        this.teamId = teamId;
    }

    String currentJwt() {
        long now = Instant.now().getEpochSecond();
        if (now - issuedAtEpoch < TTL_SECONDS && !cachedJwt.isEmpty()) {
            return cachedJwt;
        }
        synchronized (this) {
            if (now - issuedAtEpoch < TTL_SECONDS && !cachedJwt.isEmpty()) {
                return cachedJwt;
            }
            cachedJwt = sign(now);
            issuedAtEpoch = now;
            return cachedJwt;
        }
    }

    private String sign(long iat) {
        try {
            String header = base64Url("{\"alg\":\"ES256\",\"kid\":\"" + keyId + "\"}");
            String claims = base64Url("{\"iss\":\"" + teamId + "\",\"iat\":" + iat + "}");
            String signingInput = header + "." + claims;

            Signature signature = Signature.getInstance("SHA256withECDSAinP1363Format");
            signature.initSign(privateKey);
            signature.update(signingInput.getBytes(StandardCharsets.UTF_8));
            String sig = Base64.getUrlEncoder().withoutPadding().encodeToString(signature.sign());
            return signingInput + "." + sig;
        } catch (Exception e) {
            throw new IllegalStateException("APNs JWT 서명 실패", e);
        }
    }

    private static PrivateKey parseKey(String pem) {
        try {
            String body = pem.replace("-----BEGIN PRIVATE KEY-----", "")
                    .replace("-----END PRIVATE KEY-----", "")
                    .replaceAll("\\s", "");
            byte[] der = Base64.getDecoder().decode(body);
            return KeyFactory.getInstance("EC").generatePrivate(new PKCS8EncodedKeySpec(der));
        } catch (Exception e) {
            throw new IllegalStateException("APNs .p8 키 파싱 실패 — PKCS8 PEM 형식이어야 한다", e);
        }
    }

    private static String base64Url(String value) {
        return Base64.getUrlEncoder().withoutPadding()
                .encodeToString(value.getBytes(StandardCharsets.UTF_8));
    }
}
