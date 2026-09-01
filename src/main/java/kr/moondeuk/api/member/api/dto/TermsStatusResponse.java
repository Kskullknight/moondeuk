package kr.moondeuk.api.member.api.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import kr.moondeuk.api.member.application.dto.TermsStatusResult;

@Schema(description = "약관 동의 상태 응답")
public record TermsStatusResponse(
        @Schema(description = "현재 버전 약관 동의 여부. 구버전에만 동의한 계정은 false — 클라이언트는 약관 화면을 다시 노출한다.")
        boolean termsAgreed,
        @Schema(description = "현재 약관 버전(약관 시행일). 동의 요청 시 이 값을 그대로 termsVersion으로 보낸다.", example = "2026-08-05")
        String currentVersion) {

    public static TermsStatusResponse from(TermsStatusResult result) {
        return new TermsStatusResponse(result.termsAgreed(), result.currentVersion());
    }
}
