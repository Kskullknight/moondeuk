package kr.moondeuk.api.billing.api;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import kr.moondeuk.api.billing.api.dto.EntitlementResponse;
import kr.moondeuk.api.billing.application.EntitlementService;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "구독·크레딧", description = "플랜과 생성 재화(버킷별 크레딧 잔액) 조회")
@RestController
@RequiredArgsConstructor
public class EntitlementController {

    private final EntitlementService entitlementService;

    @Operation(summary = "내 플랜·생성 재화 조회",
            description = "tier(free/premium)와 버킷별 크레딧 잔액을 반환한다 — subscription(구독 크레딧, 이월 없음) / purchased(유효기간 없음) / total. credit.balance·monthlyQuota 는 구버전 앱 호환용(deprecated).")
    @GetMapping("/api/members/me/entitlement")
    public EntitlementResponse getEntitlement(@AuthenticationPrincipal Jwt jwt) {
        return EntitlementResponse.from(entitlementService.getEntitlement(jwt.getSubject()));
    }
}
