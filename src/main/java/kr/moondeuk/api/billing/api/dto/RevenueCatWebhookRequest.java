package kr.moondeuk.api.billing.api.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.List;

// RevenueCat 웹훅 페이로드 중 구독 상태·크레딧 팩 지급에 필요한 필드만 매핑한다.
// https://www.revenuecat.com/docs/integrations/webhooks
@JsonIgnoreProperties(ignoreUnknown = true)
public record RevenueCatWebhookRequest(Event event) {

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Event(
            String id,
            String type,
            @JsonProperty("app_user_id") String appUserId,
            @JsonProperty("entitlement_ids") List<String> entitlementIds,
            @JsonProperty("expiration_at_ms") Long expirationAtMs,
            // Google Play 구독은 "<subscription_id>:<base_plan_id>", 소모성 인앱은 상품 ID 그대로
            @JsonProperty("product_id") String productId,
            @JsonProperty("period_type") String periodType,
            @JsonProperty("transaction_id") String transactionId,
            String store,
            String environment,
            // CANCELLATION 이벤트에서만 채워진다. CUSTOMER_SUPPORT = 환불(즉시 회수 대상),
            // UNSUBSCRIBE = 자동갱신 해지(기간말까지 접근 유지). https://www.revenuecat.com/docs/integrations/webhooks/event-types-and-fields
            @JsonProperty("cancel_reason") String cancelReason
    ) {
    }
}
