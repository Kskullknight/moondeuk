package kr.moondeuk.api.billing.api.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.List;

// RevenueCat 웹훅 페이로드 중 구독 상태 반영에 필요한 필드만 매핑한다.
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
            String store,
            String environment
    ) {
    }
}
