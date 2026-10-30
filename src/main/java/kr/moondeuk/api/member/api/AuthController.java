package kr.moondeuk.api.member.api;

import kr.moondeuk.api.member.api.dto.AppleLoginRequest;
import kr.moondeuk.api.member.api.dto.GoogleLoginRequest;
import kr.moondeuk.api.member.api.dto.LoginResponse;
import kr.moondeuk.api.member.api.dto.RefreshRequest;
import kr.moondeuk.api.member.api.dto.TokenResponse;
import kr.moondeuk.api.member.application.AuthService;
import kr.moondeuk.api.member.domain.LoginProvider;
import kr.moondeuk.api.shared.auth.TokenPair;
import kr.moondeuk.api.shared.auth.TokenService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirements;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "인증", description = "소셜 로그인(구글·애플) 및 자체 토큰 발급·회전·폐기")
@SecurityRequirements // 인증 엔드포인트는 JWT 없이 호출한다 — 전역 bearerAuth 요구 해제
@RestController
@RequestMapping("/api/auth")
@RequiredArgsConstructor
public class AuthController {

    private final AuthService authService;
    private final TokenService tokenService;

    @Operation(summary = "구글 로그인", description = "클라이언트가 받은 구글 ID 토큰을 검증하고 자체 액세스/리프레시 토큰을 발급한다. 미가입 시 agreedTermsVersion이 현재 약관 버전과 일치해야 가입된다.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "로그인 성공, 토큰 쌍 발급", useReturnTypeSchema = true),
            @ApiResponse(responseCode = "401", description = "유효하지 않은 구글 ID 토큰"),
            @ApiResponse(responseCode = "428", description = "신규 가입인데 현재 약관 동의가 없음 — code=TERMS_AGREEMENT_REQUIRED, currentVersion 포함")
    })
    @PostMapping("/google")
    public LoginResponse loginWithGoogle(@RequestBody GoogleLoginRequest request) {
        return LoginResponse.from(
                authService.login(LoginProvider.GOOGLE, request.idToken(), request.agreedTermsVersion()));
    }

    @Operation(summary = "애플 로그인", description = "클라이언트가 받은 애플 identity token을 검증하고 자체 액세스/리프레시 토큰을 발급한다. 미가입 시 agreedTermsVersion이 현재 약관 버전과 일치해야 가입된다. authorizationCode가 있으면 refresh token으로 교환해 보관했다가 탈퇴 시 애플 연결 해제(revoke)에 쓴다. 애플 웹 로그인(Android) 토큰은 nonce 원문이 필수다.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "로그인 성공, 토큰 쌍 발급", useReturnTypeSchema = true),
            @ApiResponse(responseCode = "401", description = "유효하지 않은 애플 identity token 또는 nonce 누락·불일치"),
            @ApiResponse(responseCode = "428", description = "신규 가입인데 현재 약관 동의가 없음 — code=TERMS_AGREEMENT_REQUIRED, currentVersion 포함")
    })
    @PostMapping("/apple")
    public LoginResponse loginWithApple(@RequestBody AppleLoginRequest request) {
        return LoginResponse.from(
                authService.login(LoginProvider.APPLE, request.idToken(), request.agreedTermsVersion(),
                        request.authorizationCode(), request.nonce()));
    }

    @Operation(summary = "토큰 재발급", description = "리프레시 토큰을 회전하여 새 액세스/리프레시 토큰 쌍을 발급한다. 기존 리프레시 토큰은 폐기된다.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "재발급 성공", useReturnTypeSchema = true),
            @ApiResponse(responseCode = "401", description = "유효하지 않거나 폐기된 리프레시 토큰")
    })
    @PostMapping("/refresh")
    public TokenResponse refresh(@RequestBody RefreshRequest request) {
        TokenPair pair = tokenService.rotate(request.refreshToken());
        return new TokenResponse(pair.accessToken(), pair.refreshToken());
    }

    @Operation(summary = "로그아웃", description = "전달된 리프레시 토큰을 폐기한다. 이미 폐기/미존재여도 오류 없이 처리된다.")
    @ApiResponse(responseCode = "204", description = "로그아웃 처리 완료")
    @PostMapping("/logout")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void logout(@RequestBody RefreshRequest request) {
        tokenService.revoke(request.refreshToken());
    }
}
