package kr.moondeuk.api.billing.application;

import kr.moondeuk.api.credit.application.CreditService;
import kr.moondeuk.api.credit.domain.CreditBalances;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

// 클라이언트 과금 표시의 단일 조회점 — 구독 여부와 버킷별 크레딧 잔액(구독 크레딧 / 유효기간 없는 크레딧).
@Service
@RequiredArgsConstructor
public class EntitlementService {

    private final SubscriptionService subscriptionService;
    private final CreditService creditService;

    public Entitlement getEntitlement(String memberId) {
        return new Entitlement(subscriptionService.isPremium(memberId), creditService.balances(memberId));
    }

    public record Entitlement(boolean premium, CreditBalances credit) {
    }
}
