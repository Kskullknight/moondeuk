package kr.moondeuk.api.connection.api;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirements;
import io.swagger.v3.oas.annotations.tags.Tag;
import kr.moondeuk.api.connection.api.dto.AuthorizeUrlResponse;
import kr.moondeuk.api.shared.auth.LoginMemberId;
import org.springframework.http.ResponseEntity;

@Tag(name = "노션 OAuth", description = "노션 워크스페이스 연동을 위한 OAuth 인가 URL 발급 및 콜백 처리")

public interface NotionOauthApi {

    @Operation(summary = "노션 인가 URL 발급", description = "회원별 state를 포함한 노션 OAuth 인가 URL을 발급한다. 클라이언트는 이 URL로 사용자를 리다이렉트한다.")
    @ApiResponse(responseCode = "200", description = "인가 URL 반환", useReturnTypeSchema = true)
    AuthorizeUrlResponse authorizeUrl(@LoginMemberId String memberId);

    @Operation(summary = "노션 OAuth 콜백",
            description = "노션이 인가 후 브라우저를 이 엔드포인트로 리다이렉트한다. 결과(성공/실패)를 앱 딥링크로 담은 앱 복귀 HTML 페이지를 반환한다. 브라우저가 토큰 없이 도착하므로 인증이 필요 없다.")
    @ApiResponse(responseCode = "200", description = "앱 복귀 페이지(성공/실패 모두 — 딥링크 자동 이동 + 수동 버튼)")
    @SecurityRequirements
        // 브라우저가 토큰 없이 도착 — 전역 bearerAuth 요구 해제
    ResponseEntity<String> callback(@Parameter(description = "노션 인가 코드") String code,
                                    @Parameter(description = "발급 시 전달한 state") String state,
                                    @Parameter(description = "노션이 반환한 오류 코드") String error);
}