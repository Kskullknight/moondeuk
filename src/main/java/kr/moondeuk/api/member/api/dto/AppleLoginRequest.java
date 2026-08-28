package kr.moondeuk.api.member.api.dto;

import io.swagger.v3.oas.annotations.media.Schema;

public record AppleLoginRequest(
        @Schema(description = "Sign in with Apple로 발급받은 identity token", requiredMode = Schema.RequiredMode.REQUIRED)
        String idToken,
        @Schema(description = "애플 authorization code — 5분 내 만료라 로그인 시점에 refresh token으로 교환해 보관하고, 탈퇴 시 애플 연결 해제(revoke)에 쓴다.", requiredMode = Schema.RequiredMode.NOT_REQUIRED)
        String authorizationCode) {
}
