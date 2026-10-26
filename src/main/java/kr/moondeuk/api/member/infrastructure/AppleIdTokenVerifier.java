package kr.moondeuk.api.member.infrastructure;

import kr.moondeuk.api.member.application.IdTokenVerifier;
import kr.moondeuk.api.member.application.dto.VerifiedIdToken;
import kr.moondeuk.api.member.domain.LoginProvider;
import kr.moondeuk.api.member.exception.InvalidIdTokenException;
import kr.moondeuk.api.shared.auth.AuthProperties;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimNames;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtTimestampValidator;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.stream.Stream;

@Component
public class AppleIdTokenVerifier implements IdTokenVerifier {

    private static final String APPLE_ISSUER = "https://appleid.apple.com";

    private final JwtDecoder decoder;
    private final AuthProperties.AppleProperties apple;
    // 앱 번들 ID + 웹 로그인 서비스 ID (DEV-677)
    private final List<String> allowedClientIds;

    public AppleIdTokenVerifier(AuthProperties properties) {
        this.apple = properties.apple();
        this.allowedClientIds = Stream.concat(apple.clientIds().stream(), apple.webClientIds().stream()).toList();
        NimbusJwtDecoder decoder = NimbusJwtDecoder
                .withJwkSetUri(apple.jwkSetUriOrDefault())
                .build();
        decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(
                new JwtTimestampValidator(),
                issuerValidator(),
                audienceValidator(allowedClientIds),
                emailValidator()));
        this.decoder = decoder;
    }

    @Override
    public LoginProvider provider() {
        return LoginProvider.APPLE;
    }

    @Override
    public VerifiedIdToken verify(String idToken) {
        return verify(idToken, null);
    }

    @Override
    public VerifiedIdToken verify(String idToken, String rawNonce) {
        Jwt jwt;
        try {
            jwt = decoder.decode(idToken);
        } catch (JwtException e) {
            throw new InvalidIdTokenException(e);
        }
        // audienceValidator 를 통과했으니 허용 목록에 든 aud 가 하나는 있다
        String clientId = jwt.getAudience().stream()
                .filter(allowedClientIds::contains)
                .findFirst()
                .orElseThrow();
        verifyNonce(jwt, clientId, rawNonce);
        return new VerifiedIdToken(jwt.getSubject(), jwt.getClaimAsString("email"), clientId);
    }

    // 웹 로그인 결과는 커스텀 스킴 링크로 앱에 전달돼 다른 앱이 가로챌 수 있다 — 서비스 ID 토큰은 nonce 원문을 가진
    // 쪽만 쓸 수 있게 nonce 를 필수로 한다. 애플은 인가 요청의 nonce 를 그대로 토큰에 싣고, 앱은 요청에 원문의
    // sha256 hex 를 넣는다(iOS SDK 관례와 같다). 번들 ID(iOS) 토큰은 nonce 가 올 때만 검증한다.
    private void verifyNonce(Jwt jwt, String clientId, String rawNonce) {
        if (rawNonce == null) {
            if (apple.isWebClientId(clientId)) {
                throw new InvalidIdTokenException("웹 로그인 토큰에는 nonce 가 필요합니다.");
            }
            return;
        }
        String nonceClaim = jwt.getClaimAsString("nonce");
        if (nonceClaim == null || !MessageDigest.isEqual(
                sha256Hex(rawNonce).getBytes(StandardCharsets.UTF_8),
                nonceClaim.getBytes(StandardCharsets.UTF_8))) {
            throw new InvalidIdTokenException("nonce 가 일치하지 않습니다.");
        }
    }

    private static String sha256Hex(String value) {
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static OAuth2TokenValidator<Jwt> issuerValidator() {
        return jwt -> APPLE_ISSUER.equals(jwt.getClaimAsString(JwtClaimNames.ISS))
                ? OAuth2TokenValidatorResult.success()
                : failure("애플이 발급한 토큰이 아닙니다.");
    }

    private static OAuth2TokenValidator<Jwt> audienceValidator(List<String> allowedClientIds) {
        return jwt -> jwt.getAudience().stream().anyMatch(allowedClientIds::contains)
                ? OAuth2TokenValidatorResult.success()
                : failure("이 앱에 발급된 토큰이 아닙니다.");
    }

    // 회원 저장에 이메일이 필수 계약이라 email 스코프 없이 발급된 토큰은 거부한다.
    // 애플은 email_verified를 boolean 또는 "true" 문자열로 보낸다.
    private static OAuth2TokenValidator<Jwt> emailValidator() {
        return jwt -> {
            if (jwt.getClaimAsString("email") == null) {
                return failure("이메일 정보가 없는 토큰입니다.");
            }
            Object verified = jwt.getClaim("email_verified");
            return Boolean.TRUE.equals(verified) || "true".equals(verified)
                    ? OAuth2TokenValidatorResult.success()
                    : failure("이메일이 인증되지 않은 계정입니다.");
        };
    }

    private static OAuth2TokenValidatorResult failure(String description) {
        return OAuth2TokenValidatorResult.failure(
                new OAuth2Error("invalid_token", description, null));
    }
}
