package kr.moondeuk.api.billing.application;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "app.billing")
public record BillingProperties(
        RevenueCatProperties revenuecat,
        CreditPackProperties creditPack
) {

    // secretApiKey는 REST API(고객 삭제)용 — 웹훅 검증 토큰과 별개다. 미설정이면 삭제 클라이언트가 무동작.
    public record RevenueCatProperties(String webhookAuthToken, String secretApiKey) {
    }

    // 소모성 크레딧 팩(판매 종료, 2026-10) — 과거 구매분 지연 웹훅·환불 처리용으로 유지.
    public record CreditPackProperties(String productId, int credits) {
    }
}
