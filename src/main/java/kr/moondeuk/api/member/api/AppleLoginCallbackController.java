package kr.moondeuk.api.member.api;

import lombok.extern.slf4j.Slf4j;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.stream.Collectors;

// Android 애플 웹 로그인 콜백 (DEV-677) — 애플이 form_post 로 보낸 결과를 앱 딥링크로 넘긴다.
// 브라우저 상대라 항상 앱 복귀 페이지 — 예외를 body 로 내보내지 않는다(GlobalExceptionHandler 로 흘리지 말 것).
// 토큰 검증·로그인은 앱이 POST /api/auth/apple 로 다시 부를 때 한다(nonce 원문은 앱만 가진다).
@Slf4j
@RestController
@RequestMapping("/api/auth/apple")
public class AppleLoginCallbackController implements AppleLoginCallbackApi {

    static final String APP_CALLBACK_URL = "moondeuk://auth/apple";

    @Override
    @PostMapping(value = "/callback", produces = MediaType.TEXT_HTML_VALUE)
    public ResponseEntity<String> callback(@RequestParam(name = "id_token", required = false) String idToken,
                                           @RequestParam(required = false) String code,
                                           @RequestParam(required = false) String state,
                                           @RequestParam(required = false) String error) {
        Map<String, String> query = new LinkedHashMap<>();
        if (error != null || idToken == null) {
            log.info("애플 웹 로그인 콜백 실패: error={} idToken={}", error, idToken != null);
            query.put("status", "error");
            query.put("reason", error != null ? error : "missing_token");
        } else {
            query.put("status", "success");
            query.put("idToken", idToken);
            if (code != null) {
                query.put("authorizationCode", code);
            }
        }
        if (state != null) {
            query.put("state", state);
        }
        return appReturnPage(APP_CALLBACK_URL + "?" + encode(query));
    }

    // state·error 는 외부 입력이다 — 값마다 URL 인코딩하면 영숫자·-_.*% 만 남아 HTML 속성·JS 문자열에 그대로 넣어도 안전하다.
    // 공백은 + 대신 %20 — Android Uri.getQueryParameter 는 + 를 공백으로 풀지 않는다.
    private static String encode(Map<String, String> query) {
        return query.entrySet().stream()
                .map(entry -> entry.getKey() + "="
                        + URLEncoder.encode(entry.getValue(), StandardCharsets.UTF_8).replace("+", "%20"))
                .collect(Collectors.joining("&"));
    }

    // 커스텀 스킴 302 는 브라우저가 제스처 없는 이동으로 막을 수 있어(노션 콜백과 같은 이유) 자동 이동 스크립트 + 수동 버튼 페이지로 응답한다
    private static ResponseEntity<String> appReturnPage(String appUrl) {
        String html = """
                <!DOCTYPE html>
                <html lang="ko">
                <head>
                <meta charset="utf-8">
                <meta name="viewport" content="width=device-width, initial-scale=1">
                <meta name="referrer" content="no-referrer">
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
                <p>애플 로그인 처리가 끝났어요.</p>
                <a href="%s">문득 앱으로 돌아가기</a>
                <script>location.replace("%s");</script>
                </body>
                </html>
                """.formatted(appUrl, appUrl);
        return ResponseEntity.ok()
                .contentType(new MediaType(MediaType.TEXT_HTML, StandardCharsets.UTF_8))
                .header("Cache-Control", "no-store")
                .body(html);
    }
}
