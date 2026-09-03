package kr.moondeuk.api.connection.api;

import kr.moondeuk.api.connection.api.dto.AuthorizeUrlResponse;
import kr.moondeuk.api.connection.application.NotionOauthService;
import kr.moondeuk.api.connection.application.NotionPageSyncService;
import kr.moondeuk.api.connection.exception.InvalidOauthStateException;
import kr.moondeuk.api.connection.infrastructure.notion.NotionProperties;
import kr.moondeuk.api.shared.auth.LoginMemberId;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;

@Slf4j
@RestController
@RequestMapping("/api/connections/notion")
@RequiredArgsConstructor
public class NotionOauthController implements NotionOauthApi{

    private final NotionOauthService oauthService;
    private final NotionPageSyncService syncService;
    private final NotionProperties properties;

    @GetMapping("/authorize-url")
    public AuthorizeUrlResponse authorizeUrl(@LoginMemberId String memberId) {
        return new AuthorizeUrlResponse(oauthService.buildAuthorizeUrl(memberId));
    }

    // 브라우저 상대라 항상 앱 복귀 페이지 — 예외를 절대 body로 내보내지 않는다 (GlobalExceptionHandler로 흘리지 말 것)
    @GetMapping(value = "/callback", produces = MediaType.TEXT_HTML_VALUE)
    public ResponseEntity<String> callback(@RequestParam(required = false) String code,
                                           @RequestParam(required = false) String state,
                                           @RequestParam(required = false) String error) {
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
        // upsert 트랜잭션 커밋 후 비동기 수집 시작 — handleCallback 안으로 옮기면 커밋 전 조회로 깨진다
        syncService.startAutoSync(connectionId);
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
