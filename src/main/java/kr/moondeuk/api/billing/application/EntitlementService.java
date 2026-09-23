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
    private final BillingProperties properties;

    public Entitlement getEntitlement(String memberId) {
        return new Entitlement(subscriptionService.isPremium(memberId), creditService.balances(memberId),
                properties.subscription().monthlyCredits());
    }

    // monthlyCredits: 결제 주기당 구독 크레딧 지급량 — 구버전 클라이언트용 월쿼터 게이지(limit)를 만드는 데만 쓴다
    public record Entitlement(boolean premium, CreditBalances credit, int monthlyCredits) {
    }
}
