package kr.moondeuk.api.member.api.dto;

import io.swagger.v3.oas.annotations.media.Schema;

public record TokenResponse(
        @Schema(description = "새 액세스 토큰(RS256 JWT)")
        String accessToken,
        @Schema(description = "회전된 새 리프레시 토큰")
        String refreshToken) {
}
