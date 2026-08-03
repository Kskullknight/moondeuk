package kr.moondeuk.api.connection.domain;

import kr.moondeuk.api.connection.exception.InvalidOauthStateException;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.InvalidKeyException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.UUID;

// 저장소 없이 자기증명하는 일회성 OAuth state. HMAC 전용 키를 쓰므로 액세스 토큰(JWT)으로 오용될 수 없다.
// 서명 방식의 트레이드오프: consume형 일회용 보장이 없어 탈취된 state가 TTL 만료까지 유효하다.
public class NotionOauthStateCodec {

    private static final String ALGORITHM = "HmacSHA256";
    private static final Base64.Encoder ENCODER = Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Decoder DECODER = Base64.getUrlDecoder();

    private final SecretKeySpec secretKey;

    public NotionOauthStateCodec(String secret) {
        this.secretKey = new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), ALGORITHM);
    }

    public String issue(String memberId, Duration ttl) {
        long expiresAtMillis = Instant.now().plus(ttl).toEpochMilli();
        String payload = expiresAtMillis + ":" + UUID.randomUUID() + ":" + memberId;
        byte[] payloadBytes = payload.getBytes(StandardCharsets.UTF_8);
        return ENCODER.encodeToString(payloadBytes) + "." + ENCODER.encodeToString(sign(payloadBytes));
    }

    // 서명·만료를 검증하고 발급 당시의 회원식별자를 되돌려준다.
    public String verify(String state) {
        int separator = state.indexOf('.');
        if (separator < 0) {
            throw new InvalidOauthStateException();
        }
        byte[] payloadBytes;
        byte[] signature;
        try {
            payloadBytes = DECODER.decode(state.substring(0, separator));
            signature = DECODER.decode(state.substring(separator + 1));
        } catch (IllegalArgumentException e) {
            throw new InvalidOauthStateException();
        }
        if (!MessageDigest.isEqual(sign(payloadBytes), signature)) {
            throw new InvalidOauthStateException();
        }

        String[] parts = new String(payloadBytes, StandardCharsets.UTF_8).split(":", 3);
        if (parts.length != 3) {
            throw new InvalidOauthStateException();
        }
        long expiresAtMillis;
        try {
            expiresAtMillis = Long.parseLong(parts[0]);
        } catch (NumberFormatException e) {
            throw new InvalidOauthStateException();
        }
        if (Instant.ofEpochMilli(expiresAtMillis).isBefore(Instant.now())) {
            throw new InvalidOauthStateException();
        }
        return parts[2];
    }

    private byte[] sign(byte[] payloadBytes) {
        try {
            Mac mac = Mac.getInstance(ALGORITHM);
            mac.init(secretKey);
            return mac.doFinal(payloadBytes);
        } catch (NoSuchAlgorithmException | InvalidKeyException e) {
            throw new IllegalStateException("HMAC 서명 생성 실패", e);
        }
    }
}
