package kr.moondeuk.api.member.api.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import kr.moondeuk.api.member.application.dto.LoginResult;

public record LoginResponse(
        @Schema(description = "자체 발급 액세스 토큰(RS256 JWT). Authorization: Bearer 헤더에 사용한다.")
        String accessToken,
        @Schema(description = "리프레시 토큰(불투명 문자열). 재발급/로그아웃에 사용한다.")
        String refreshToken,
        @Schema(description = "온보딩 완료 여부")
        boolean onboardCompleted,
        @Schema(description = "삭제 여부")
        boolean deleted) {

    public static LoginResponse from(LoginResult result) {
        return new LoginResponse(result.accessToken(), result.refreshToken(), result.onboardCompleted(), result.deleted());
    }
}
