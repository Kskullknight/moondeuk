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

    public record AppleProperties(List<String> clientIds, String jwkSetUri) {

        private static final String DEFAULT_JWK_SET_URI = "https://appleid.apple.com/auth/keys";

        public String jwkSetUriOrDefault() {
            return jwkSetUri != null ? jwkSetUri : DEFAULT_JWK_SET_URI;
        }
    }

    public record JwtKeyProperties(String privateKey, String publicKey) {
    }
}
