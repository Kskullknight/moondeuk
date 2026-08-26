package kr.moondeuk.api.billing.application;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "app.billing")
public record BillingProperties(
        RevenueCatProperties revenuecat,
        QuotaProperties quota
) {

    public record RevenueCatProperties(String webhookAuthToken) {
    }

    // freeMonthlyFiles 제거 — 무료 회원은 크레딧(credit 모듈)으로 게이트된다(DEV-432).
    public record QuotaProperties(int premiumMonthlyFiles) {
    }
}
