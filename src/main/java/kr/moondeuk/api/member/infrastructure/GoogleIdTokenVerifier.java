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
import java.util.Set;

@Component
public class GoogleIdTokenVerifier implements IdTokenVerifier {

    // 구글 ID 토큰의 iss는 두 형태가 모두 존재한다
    private static final Set<String> GOOGLE_ISSUERS =
            Set.of("https://accounts.google.com", "accounts.google.com");

    private final JwtDecoder decoder;

    public GoogleIdTokenVerifier(AuthProperties properties) {
        NimbusJwtDecoder decoder = NimbusJwtDecoder
                .withJwkSetUri(properties.google().jwkSetUriOrDefault())
                .build();
        decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(
                new JwtTimestampValidator(),
                issuerValidator(),
                audienceValidator(properties.google().clientIds()),
                emailVerifiedValidator()));
        this.decoder = decoder;
    }

    @Override
    public LoginProvider provider() {
        return LoginProvider.GOOGLE;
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
        return jwt -> GOOGLE_ISSUERS.contains(jwt.getClaimAsString(JwtClaimNames.ISS))
                ? OAuth2TokenValidatorResult.success()
                : failure("구글이 발급한 토큰이 아닙니다.");
    }

    private static OAuth2TokenValidator<Jwt> audienceValidator(List<String> allowedClientIds) {
        return jwt -> jwt.getAudience().stream().anyMatch(allowedClientIds::contains)
                ? OAuth2TokenValidatorResult.success()
                : failure("이 앱에 발급된 토큰이 아닙니다.");
    }

    private static OAuth2TokenValidator<Jwt> emailVerifiedValidator() {
        return jwt -> Boolean.TRUE.equals(jwt.getClaim("email_verified"))
                ? OAuth2TokenValidatorResult.success()
                : failure("이메일이 인증되지 않은 계정입니다.");
    }

    private static OAuth2TokenValidatorResult failure(String description) {
        return OAuth2TokenValidatorResult.failure(
                new OAuth2Error("invalid_token", description, null));
    }
}
