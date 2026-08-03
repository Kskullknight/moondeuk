package kr.moondeuk.api.shared.debug;

import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

// Sentry 연동 검증용 임시 엔드포인트. dev 프로파일에서만 빈으로 등록되며,
// SecurityConfig의 /api/dev/** permitAll 규칙과 함께 인증 없이 호출된다.
// 검증이 끝나면 이 파일과 permitAll 규칙을 함께 제거한다.
@Slf4j
@Profile("dev")
@RestController
@RequestMapping("/api/dev")
public class SentryTestController {

    // 미처리 예외 경로 — Sentry Spring 통합이 500을 이슈로 캡처한다.
    @GetMapping("/sentry-test")
    public void throwUnhandled() {
        throw new IllegalStateException("Sentry 연동 검증용 의도적 예외 (dev only)");
    }

    // ERROR 로그 경로 — logback appender가 Sentry로 승격한다.
    @GetMapping("/sentry-test-log")
    public String logError() {
        log.error("Sentry 연동 검증용 ERROR 로그 (dev only)",
                new RuntimeException("의도적 스택트레이스"));
        return "logged";
    }
}
