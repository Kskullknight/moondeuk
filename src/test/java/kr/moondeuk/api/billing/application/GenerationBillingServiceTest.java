package kr.moondeuk.api.billing.application;

import kr.moondeuk.api.credit.application.CreditService;
import kr.moondeuk.api.credit.application.CreditService.JobCharge;
import kr.moondeuk.api.credit.exception.InsufficientCreditException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class GenerationBillingServiceTest {

    private static final List<JobCharge> CHARGES = List.of(new JobCharge("j1", 2), new JobCharge("j2", 3));

    private final SubscriptionService subscriptionService = mock(SubscriptionService.class);
    private final CreditService creditService = mock(CreditService.class);
    private final GenerationBillingService service =
            new GenerationBillingService(subscriptionService, creditService);

    @Test
    @DisplayName("구독 회원 과금 — 구독 크레딧을 소멸시키지 않고 잡별로 선차감한다")
    void charge_premium_spendsWithoutExpiring() {
        when(subscriptionService.isPremium("m")).thenReturn(true);

        service.charge("m", CHARGES);

        verify(creditService).spendForJobs("m", CHARGES);
        verify(creditService, never()).expireSubscription(any(), any());
    }

    @Test
    @DisplayName("안전망 — 구독이 끝났으면 남은 구독 크레딧을 차감 전에 소멸시킨다(만료 웹훅 누락 방어)")
    void charge_notPremium_expiresStaleSubscriptionCreditFirst() {
        when(subscriptionService.isPremium("m")).thenReturn(false);

        service.charge("m", CHARGES);

        InOrder order = inOrder(creditService);
        order.verify(creditService).expireSubscription("m", null);
        order.verify(creditService).spendForJobs("m", CHARGES);
    }

    @Test
    @DisplayName("크레딧 부족 — 차감 예외를 그대로 전파한다(403 INSUFFICIENT_CREDIT)")
    void charge_insufficient_propagates() {
        when(subscriptionService.isPremium("m")).thenReturn(true);
        doThrow(new InsufficientCreditException(1, 5)).when(creditService).spendForJobs("m", CHARGES);

        assertThatThrownBy(() -> service.charge("m", CHARGES)).isInstanceOf(InsufficientCreditException.class);
    }

    @Test
    @DisplayName("과금 취소 — 그 잡의 선차감 전량을 환불한다")
    void cancelCharge_refundsWholeJob() {
        service.cancelCharge("m", "j1", 2);

        verify(creditService).refundJob("m", "j1", 2);
    }

    @Test
    @DisplayName("정산 — 실패 파일분만 환불한다(순비용 = 성공 파일)")
    void settle_refundsFailedFiles() {
        service.settle("m", "j1", 5, 3);

        verify(creditService).refundJob("m", "j1", 2);
    }
}
