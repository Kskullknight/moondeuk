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
        boolean deleted,
        @Schema(description = "현재 버전 약관 동의 여부. false면(미동의 또는 약관 개정) 클라이언트는 약관 동의 화면을 노출한다.")
        boolean termsAgreed) {

    public static LoginResponse from(LoginResult result) {
        return new LoginResponse(result.accessToken(), result.refreshToken(), result.onboardCompleted(),
                result.deleted(), result.termsAgreed());
    }
}
