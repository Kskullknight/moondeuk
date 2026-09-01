package kr.moondeuk.api.shared.auth;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;
import java.util.List;

@ConfigurationProperties(prefix = "app.auth")
public record AuthProperties(
        GoogleProperties google,
        AppleProperties apple,
        Duration accessTokenTtl,
        Duration refreshTokenTtl,
        JwtKeyProperties jwt
) {

    public record GoogleProperties(List<String> clientIds, String jwkSetUri) {

        private static final String DEFAULT_JWK_SET_URI = "https://www.googleapis.com/oauth2/v3/certs";

        public String jwkSetUriOrDefault() {
            return jwkSetUri != null ? jwkSetUri : DEFAULT_JWK_SET_URI;
        }
    }

    public record AppleProperties(List<String> clientIds, String jwkSetUri, AppleRevokeProperties revoke) {

        private static final String DEFAULT_JWK_SET_URI = "https://appleid.apple.com/auth/keys";

        public String jwkSetUriOrDefault() {
            return jwkSetUri != null ? jwkSetUri : DEFAULT_JWK_SET_URI;
        }

        // 앱의 client_id = 로그인에 쓰는 대표 번들 ID (clientIds 첫 항목)
        public String primaryClientId() {
            return clientIds.get(0);
        }
    }

    // Sign in with Apple 서버 키 — 미설정이면 revoke 기능 전체가 비활성(로그인은 영향 없음)
    public record AppleRevokeProperties(String teamId, String keyId, String privateKey) {

        public boolean isConfigured() {
            return notBlank(teamId) && notBlank(keyId) && notBlank(privateKey);
        }

        private static boolean notBlank(String value) {
            return value != null && !value.isBlank();
        }
    }

    public record JwtKeyProperties(String privateKey, String publicKey) {
    }
}
