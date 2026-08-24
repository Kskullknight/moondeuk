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

import java.util.List;

@Component
public class AppleIdTokenVerifier implements IdTokenVerifier {

    private static final String APPLE_ISSUER = "https://appleid.apple.com";

    private final JwtDecoder decoder;

    public AppleIdTokenVerifier(AuthProperties properties) {
        NimbusJwtDecoder decoder = NimbusJwtDecoder
                .withJwkSetUri(properties.apple().jwkSetUriOrDefault())
                .build();
        decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(
                new JwtTimestampValidator(),
                issuerValidator(),
                audienceValidator(properties.apple().clientIds()),
                emailValidator()));
        this.decoder = decoder;
    }

    @Override
    public LoginProvider provider() {
        return LoginProvider.APPLE;
    }

    @Override
    public VerifiedIdToken verify(String idToken) {
        try {
            Jwt jwt = decoder.decode(idToken);
            return new VerifiedIdToken(jwt.getSubject(), jwt.getClaimAsString("email"));
        } catch (JwtException e) {
            throw new InvalidIdTokenException(e);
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
