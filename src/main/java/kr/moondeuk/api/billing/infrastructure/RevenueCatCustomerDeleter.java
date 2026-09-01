package kr.moondeuk.api.billing.infrastructure;

import kr.moondeuk.api.billing.application.BillingProperties;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

// 탈퇴 유예(30일) 경과 후 하드 삭제 시점에 RevenueCat 쪽 고객 데이터를 함께 지운다 —
// 개인정보처리방침 §5-1 "회원 탈퇴 시 파기" 약속의 이행분. app_user_id = memberId(JWT sub).
// 실패해도 purge 본 흐름을 막지 않는 베스트에포트 클라이언트. 키(secret-api-key) 미설정
// 환경(dev 등)에서는 조용히 무동작한다. 유예 중 복구를 위해 소프트 삭제 시점에는 호출하지 않는다.
@Slf4j
@Component
public class RevenueCatCustomerDeleter {

    private static final String DEFAULT_BASE_URL = "https://api.revenuecat.com";

    private final BillingProperties.RevenueCatProperties revenuecat;
    private final RestClient restClient;

    @Autowired
    public RevenueCatCustomerDeleter(BillingProperties properties) {
        this(properties, DEFAULT_BASE_URL);
    }

    RevenueCatCustomerDeleter(BillingProperties properties, String baseUrl) {
        this.revenuecat = properties.revenuecat();
        this.restClient = RestClient.builder().baseUrl(baseUrl).build();
    }

    public void deleteQuietly(String memberId) {
        if (revenuecat == null || revenuecat.secretApiKey() == null || revenuecat.secretApiKey().isBlank()) {
            return;
        }
        try {
            restClient.delete()
                    .uri("/v1/subscribers/{appUserId}", memberId)
                    .header("Authorization", "Bearer " + revenuecat.secretApiKey())
                    .retrieve()
                    .toBodilessEntity();
            log.info("RevenueCat 고객 데이터 삭제 완료: memberId={}", memberId);
        } catch (RestClientResponseException e) {
            if (e.getStatusCode().value() == HttpStatus.NOT_FOUND.value()) {
                // 결제 이력이 없어 RevenueCat에 고객이 만들어진 적 없는 회원 — 지울 것이 없다
                return;
            }
            log.warn("RevenueCat 고객 데이터 삭제 실패 — 원격 사본이 남는다. 수동 삭제 필요: memberId={}, status={}",
                    memberId, e.getStatusCode().value(), e);
        } catch (Exception e) {
            log.warn("RevenueCat 고객 데이터 삭제 실패 — 원격 사본이 남는다. 수동 삭제 필요: memberId={}", memberId, e);
        }
    }
}
