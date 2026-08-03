package kr.moondeuk.api.member.api.dto;

import io.swagger.v3.oas.annotations.media.Schema;

public record RefreshRequest(
        @Schema(description = "재발급/폐기할 리프레시 토큰", requiredMode = Schema.RequiredMode.REQUIRED)
        String refreshToken) {
}
