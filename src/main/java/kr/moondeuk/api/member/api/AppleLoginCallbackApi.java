package kr.moondeuk.api.member.api;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirements;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.ResponseEntity;

@Tag(name = "인증", description = "소셜 로그인(구글·애플) 및 자체 토큰 발급·회전·폐기")
public interface AppleLoginCallbackApi {

    @Operation(summary = "애플 웹 로그인 콜백",
            description = "Android 의 애플 웹 로그인(서비스 ID, response_mode=form_post)에서 애플이 결과를 POST 하는 주소. "
                    + "값을 검증하지 않고 앱 딥링크 moondeuk://auth/apple 에 담아 앱 복귀 HTML 페이지로 돌려준다 — "
                    + "성공 status=success&idToken=&authorizationCode=&state=, 실패 status=error&reason=(애플 error 또는 "
                    + "missing_token). 앱은 state 를 대조한 뒤 POST /api/auth/apple 에 nonce 원문과 함께 보낸다(DEV-677).")
    @ApiResponse(responseCode = "200", description = "앱 복귀 페이지(성공/실패 모두 — 딥링크 자동 이동 + 수동 버튼)")
    @SecurityRequirements // 애플이 브라우저로 form POST — 토큰 없이 도착한다
    ResponseEntity<String> callback(@Parameter(description = "애플 identity token") String idToken,
                                    @Parameter(description = "애플 authorization code") String code,
                                    @Parameter(description = "인가 요청 때 앱이 보낸 state") String state,
                                    @Parameter(description = "애플이 반환한 오류 코드(예: user_cancelled_authorize)") String error);
}
