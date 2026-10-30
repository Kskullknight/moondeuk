package kr.moondeuk.api.member.api.dto;

import io.swagger.v3.oas.annotations.media.Schema;

public record AppleLoginRequest(
        @Schema(description = "Sign in with Apple로 발급받은 identity token", requiredMode = Schema.RequiredMode.REQUIRED)
        String idToken,
        @Schema(description = "애플 authorization code — 5분 내 만료라 로그인 시점에 refresh token으로 교환해 보관하고, 탈퇴 시 애플 연결 해제(revoke)에 쓴다.", requiredMode = Schema.RequiredMode.NOT_REQUIRED)
        String authorizationCode,
        @Schema(description = "사용자가 동의한 약관 버전 — 신규 가입 시 현재 버전과 일치해야 회원이 생성된다. 기존 회원 로그인에서는 무시된다.",
                requiredMode = Schema.RequiredMode.NOT_REQUIRED)
        String agreedTermsVersion,
        @Schema(description = "인가 요청 전에 앱이 만든 nonce 원문 — 서버가 identity token 의 nonce 클레임과 sha256 hex 로 대조한다. "
                + "애플 웹 로그인(Android) 토큰은 필수, iOS 토큰은 보낼 때만 검증한다.",
                requiredMode = Schema.RequiredMode.NOT_REQUIRED)
        String nonce) {
}
