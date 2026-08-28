package kr.moondeuk.api.billing.application;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "app.billing")
public record BillingProperties(
        RevenueCatProperties revenuecat,
        QuotaProperties quota,
        CreditPackProperties creditPack
) {

    // secretApiKey는 REST API(고객 삭제)용 — 웹훅 검증 토큰과 별개다. 미설정이면 삭제 클라이언트가 무동작.
    public record RevenueCatProperties(String webhookAuthToken, String secretApiKey) {
    }

    // freeMonthlyFiles 제거 — 무료 회원은 크레딧(credit 모듈)으로 게이트된다(DEV-432).
    public record QuotaProperties(int premiumMonthlyFiles) {
    }

    // 소모성 크레딧 팩 — RevenueCat NON_RENEWING_PURCHASE 의 product_id 가 productId 와 같으면 credits 만큼 지급.
    public record CreditPackProperties(String productId, int credits) {
    }
}
