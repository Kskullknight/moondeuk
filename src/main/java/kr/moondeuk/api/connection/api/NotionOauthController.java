package kr.moondeuk.api.connection.api;

import kr.moondeuk.api.connection.api.dto.AuthorizeUrlResponse;
import kr.moondeuk.api.connection.application.NotionOauthService;
import kr.moondeuk.api.connection.application.NotionPageSyncService;
import kr.moondeuk.api.connection.exception.InvalidOauthStateException;
import kr.moondeuk.api.connection.infrastructure.notion.NotionProperties;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirements;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.net.URI;

@Tag(name = "노션 OAuth", description = "노션 워크스페이스 연동을 위한 OAuth 인가 URL 발급 및 콜백 처리")
@Slf4j
@RestController
@RequestMapping("/api/connections/notion")
@RequiredArgsConstructor
public class NotionOauthController {

    private final NotionOauthService oauthService;
    private final NotionPageSyncService syncService;
    private final NotionProperties properties;

    @Operation(summary = "노션 인가 URL 발급", description = "회원별 state를 포함한 노션 OAuth 인가 URL을 발급한다. 클라이언트는 이 URL로 사용자를 리다이렉트한다.")
    @ApiResponse(responseCode = "200", description = "인가 URL 반환", useReturnTypeSchema = true)
    @GetMapping("/authorize-url")
    public AuthorizeUrlResponse authorizeUrl(@AuthenticationPrincipal Jwt jwt) {
        return new AuthorizeUrlResponse(oauthService.buildAuthorizeUrl(jwt.getSubject()));
    }

    @Operation(summary = "노션 OAuth 콜백",
            description = "노션이 인가 후 브라우저를 이 엔드포인트로 리다이렉트한다. 결과(성공/실패)를 앱 콜백 URL로 302 리다이렉트하며, 응답 본문은 없다. 브라우저가 토큰 없이 도착하므로 인증이 필요 없다.")
    @ApiResponse(responseCode = "302", description = "앱 콜백 URL로 리다이렉트(성공/실패 모두)")
    @SecurityRequirements // 브라우저가 토큰 없이 도착 — 전역 bearerAuth 요구 해제
    // 브라우저 상대라 항상 302 — 예외를 절대 body로 내보내지 않는다 (GlobalExceptionHandler로 흘리지 말 것)
    @GetMapping("/callback")
    public ResponseEntity<Void> callback(@Parameter(description = "노션 인가 코드") @RequestParam(required = false) String code,
                                         @Parameter(description = "발급 시 전달한 state") @RequestParam(required = false) String state,
                                         @Parameter(description = "노션이 반환한 오류 코드") @RequestParam(required = false) String error) {
        if (error != null || code == null || state == null) {
            return redirect("status=error&reason=denied");
        }

        String connectionId;
        try {
            connectionId = oauthService.handleCallback(code, state);
        } catch (InvalidOauthStateException e) {
            return redirect("status=error&reason=invalid_state");
        } catch (Exception e) {
            log.error("노션 콜백 처리에 실패했습니다.", e);
            return redirect("status=error&reason=notion_error");
        }

        // upsert 트랜잭션 커밋 후 비동기 수집 시작
        if (syncService.tryMarkSyncing(connectionId)) {
            syncService.syncAsync(connectionId);
        }
        return redirect("status=success&connectionId=" + connectionId);
    }

    private ResponseEntity<Void> redirect(String query) {
        return ResponseEntity.status(HttpStatus.FOUND)
                .location(URI.create(properties.appCallbackUrl() + "?" + query))
                .build();
    }
}
