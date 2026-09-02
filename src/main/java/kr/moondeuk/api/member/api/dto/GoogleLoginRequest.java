package kr.moondeuk.api.member.api.dto;

import io.swagger.v3.oas.annotations.media.Schema;

public record GoogleLoginRequest(
        @Schema(description = "구글 Sign-In으로 발급받은 ID 토큰", requiredMode = Schema.RequiredMode.REQUIRED)
        String idToken,
        @Schema(description = "사용자가 동의한 약관 버전 — 신규 가입 시 현재 버전과 일치해야 회원이 생성된다. 기존 회원 로그인에서는 무시된다.",
                requiredMode = Schema.RequiredMode.NOT_REQUIRED)
        String agreedTermsVersion) {
}
