package kr.moondeuk.api.billing.api;

import io.swagger.v3.oas.annotations.Hidden;
import kr.moondeuk.api.billing.api.dto.RevenueCatWebhookRequest;
import kr.moondeuk.api.billing.application.BillingProperties;
import kr.moondeuk.api.billing.application.SubscriptionService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

// RevenueCat 대시보드에 설정한 Authorization 헤더 값 그대로를 대조한다(서명 방식 아님).
// 비2xx 응답 시 RevenueCat이 재전송하므로, 처리 불가 페이로드는 로그만 남기고 200을 준다.
@Hidden // 외부 웹훅 — Swagger 문서에 노출하지 않는다
@Slf4j
@RestController
@RequiredArgsConstructor
public class RevenueCatWebhookController {

    private final SubscriptionService subscriptionService;
    private final BillingProperties properties;

    @PostMapping("/api/webhooks/revenuecat")
    public ResponseEntity<Void> handle(@RequestHeader(value = "Authorization", required = false) String authorization,
                                       @RequestBody RevenueCatWebhookRequest request) {
        if (!authorized(authorization)) {
            return ResponseEntity.status(401).build();
        }
        subscriptionService.handleWebhookEvent(request.event());
        return ResponseEntity.ok().build();
    }

    // 토큰 미설정 시 전면 거부(fail-closed) — 설정 없이 열린 웹훅으로 구독 상태가 위조되면 안 된다.
    private boolean authorized(String authorization) {
        String expected = properties.revenuecat().webhookAuthToken();
        if (expected == null || expected.isBlank() || authorization == null) {
            return false;
        }
        return MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.UTF_8),
                authorization.getBytes(StandardCharsets.UTF_8));
    }
}
