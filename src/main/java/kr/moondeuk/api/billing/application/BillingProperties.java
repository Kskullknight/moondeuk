package kr.moondeuk.api.billing.application;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "app.billing")
public record BillingProperties(
        RevenueCatProperties revenuecat,
        SubscriptionProperties subscription,
        CreditPackProperties creditPack
) {

    // secretApiKey는 REST API(고객 삭제)용 — 웹훅 검증 토큰과 별개다. 미설정이면 삭제 클라이언트가 무동작.
    public record RevenueCatProperties(String webhookAuthToken, String secretApiKey) {
    }

    // 구독 결제 주기마다 지급하는 구독 크레딧 수(이월 없음) — 스토어 등록정보 "문득 베이직 매월 10번"과 같아야 한다.
    public record SubscriptionProperties(int monthlyCredits) {
    }

    // 소모성 크레딧 팩 — RevenueCat NON_RENEWING_PURCHASE 의 product_id 가 productId 와 같으면 credits 만큼 지급.
    public record CreditPackProperties(String productId, int credits) {
    }
}
