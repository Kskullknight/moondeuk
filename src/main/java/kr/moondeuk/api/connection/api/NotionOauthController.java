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
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;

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
            description = "노션이 인가 후 브라우저를 이 엔드포인트로 리다이렉트한다. 결과(성공/실패)를 앱 딥링크로 담은 앱 복귀 HTML 페이지를 반환한다. 브라우저가 토큰 없이 도착하므로 인증이 필요 없다.")
    @ApiResponse(responseCode = "200", description = "앱 복귀 페이지(성공/실패 모두 — 딥링크 자동 이동 + 수동 버튼)")
    @SecurityRequirements // 브라우저가 토큰 없이 도착 — 전역 bearerAuth 요구 해제
    // 브라우저 상대라 항상 앱 복귀 페이지 — 예외를 절대 body로 내보내지 않는다 (GlobalExceptionHandler로 흘리지 말 것)
    @GetMapping(value = "/callback", produces = MediaType.TEXT_HTML_VALUE)
    public ResponseEntity<String> callback(@Parameter(description = "노션 인가 코드") @RequestParam(required = false) String code,
                                           @Parameter(description = "발급 시 전달한 state") @RequestParam(required = false) String state,
                                           @Parameter(description = "노션이 반환한 오류 코드") @RequestParam(required = false) String error) {
        if (error != null || code == null || state == null) {
            return appReturnPage("status=error&reason=denied");
        }

        String connectionId;
        try {
            connectionId = oauthService.handleCallback(code, state);
        } catch (InvalidOauthStateException e) {
            return appReturnPage("status=error&reason=invalid_state");
        } catch (Exception e) {
            log.error("노션 콜백 처리에 실패했습니다.", e);
            return appReturnPage("status=error&reason=notion_error");
        }

        // upsert 트랜잭션 커밋 후 비동기 수집 시작
        if (syncService.tryMarkSyncing(connectionId)) {
            syncService.syncAsync(connectionId);
        }
        return appReturnPage("status=success&connectionId=" + connectionId);
    }

    // 302 → 커스텀 스킴 이동은 WebKit이 제스처 없는 리다이렉트로 보고 다운로드로 강등하는 경우가 있어(iOS 26 확인),
    // 자동 이동 스크립트 + 수동 버튼(사용자 제스처 보장)을 담은 페이지로 응답한다. query는 서버 생성 값만 포함한다.
    private ResponseEntity<String> appReturnPage(String query) {
        String appUrl = properties.appCallbackUrl() + "?" + query;
        String html = """
                <!DOCTYPE html>
                <html lang="ko">
                <head>
                <meta charset="utf-8">
                <meta name="viewport" content="width=device-width, initial-scale=1">
                <title>문득</title>
                <style>
                body{font-family:-apple-system,BlinkMacSystemFont,sans-serif;background:#F7F2E7;
                     display:flex;flex-direction:column;align-items:center;justify-content:center;
                     min-height:100vh;margin:0;gap:28px}
                p{color:#4A3F30;font-size:16px;margin:0}
                a{background:#A9805B;color:#fff;text-decoration:none;padding:14px 32px;
                  border-radius:14px;font-size:16px;font-weight:500}
                </style>
                </head>
                <body>
                <p>노션 연동 처리가 끝났어요.</p>
                <a href="%s">문득 앱으로 돌아가기</a>
                <script>location.replace("%s");</script>
                </body>
                </html>
                """.formatted(appUrl, appUrl);
        return ResponseEntity.ok()
                .contentType(new MediaType(MediaType.TEXT_HTML, StandardCharsets.UTF_8))
                .body(html);
    }
}
