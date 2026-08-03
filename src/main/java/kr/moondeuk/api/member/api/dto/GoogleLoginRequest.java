package kr.moondeuk.api.member.api.dto;

import io.swagger.v3.oas.annotations.media.Schema;

public record GoogleLoginRequest(
        @Schema(description = "구글 Sign-In으로 발급받은 ID 토큰", requiredMode = Schema.RequiredMode.REQUIRED)
        String idToken) {
}
