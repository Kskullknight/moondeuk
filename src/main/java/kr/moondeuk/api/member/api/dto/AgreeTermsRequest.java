package kr.moondeuk.api.member.api.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;

@Schema(description = "약관 동의 요청")
public record AgreeTermsRequest(
        @Schema(description = "사용자가 실제로 본 약관 버전. 서버 현재 버전과 다르면 409를 반환한다.", example = "2026-08-05")
        @NotBlank String termsVersion) {
}
