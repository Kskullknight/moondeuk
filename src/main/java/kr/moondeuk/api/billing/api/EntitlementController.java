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

@Tag(name = "구독·크레딧", description = "플랜과 생성 재화(크레딧 잔액·월쿼터) 조회")
@RestController
@RequiredArgsConstructor
public class EntitlementController {

    private final EntitlementService entitlementService;

    @Operation(summary = "내 플랜·생성 재화 조회",
            description = "tier(free/premium), 크레딧 잔액, 구독 회원은 월쿼터(limit/used/remaining)를 반환한다. 무료 회원은 monthlyQuota가 null.")
    @GetMapping("/api/members/me/entitlement")
    public EntitlementResponse getEntitlement(@AuthenticationPrincipal Jwt jwt) {
        return EntitlementResponse.from(entitlementService.getEntitlement(jwt.getSubject()));
    }
}
