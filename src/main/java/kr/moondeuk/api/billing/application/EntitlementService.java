package kr.moondeuk.api.billing.application;

import kr.moondeuk.api.billing.application.dto.QuotaStatus;
import kr.moondeuk.api.credit.application.CreditService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

// 클라이언트 과금 표시의 단일 조회점 — 무료: 크레딧 잔액, 구독: 잔액(보존) + 월쿼터 게이지.
@Service
@RequiredArgsConstructor
public class EntitlementService {

    private final SubscriptionService subscriptionService;
    private final QuotaService quotaService;
    private final CreditService creditService;

    public Entitlement getEntitlement(String memberId) {
        boolean premium = subscriptionService.isPremium(memberId);
        return new Entitlement(
                premium,
                creditService.balanceOf(memberId),
                premium ? quotaService.premiumStatus(memberId) : null);
    }

    public record Entitlement(boolean premium, int creditBalance, QuotaStatus monthlyQuota) {
    }
}
