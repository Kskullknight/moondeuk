package kr.moondeuk.api.billing.application;

import kr.moondeuk.api.credit.application.CreditService;
import kr.moondeuk.api.credit.application.CreditService.JobCharge;
import kr.moondeuk.api.credit.exception.InsufficientCreditException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

// 2026-10 토큰 비례 개편 — 무료는 크레딧 선차감, 프리미엄(구독 활성)은 무차감(무제한).
class GenerationBillingServiceTest {

    private static final List<JobCharge> CHARGES = List.of(new JobCharge("j1", 2), new JobCharge("j2", 3));

    private final SubscriptionService subscriptionService = mock(SubscriptionService.class);
    private final CreditService creditService = mock(CreditService.class);
    private final GenerationBillingService service =
            new GenerationBillingService(subscriptionService, creditService);

    @Test
    @DisplayName("프리미엄 과금 — 무제한이라 크레딧을 전혀 건드리지 않는다")
    void charge_premium_skipsSpending() {
        when(subscriptionService.isPremium("m")).thenReturn(true);

        service.charge("m", CHARGES);

        verifyNoInteractions(creditService);
    }

    @Test
    @DisplayName("무료 회원 과금 — 잡별 토큰 비례 크레딧을 선차감한다")
    void charge_free_spendsPerJob() {
        when(subscriptionService.isPremium("m")).thenReturn(false);

        service.charge("m", CHARGES);

        verify(creditService).spendForJobs("m", CHARGES);
    }

    @Test
    @DisplayName("크레딧 부족 — 차감 예외를 그대로 전파한다(403 INSUFFICIENT_CREDIT)")
    void charge_insufficient_propagates() {
        when(subscriptionService.isPremium("m")).thenReturn(false);
        doThrow(new InsufficientCreditException(1, 5)).when(creditService).spendForJobs("m", CHARGES);

        assertThatThrownBy(() -> service.charge("m", CHARGES)).isInstanceOf(InsufficientCreditException.class);
    }

    @Test
    @DisplayName("과금 취소 — 그 잡의 선차감 전량(크레딧)을 환불한다")
    void cancelCharge_refundsWholeJob() {
        service.cancelCharge("m", "j1", 2);

        verify(creditService).refundJob("m", "j1", 2);
    }

    @Test
    @DisplayName("정산 — 실패 파일분 크레딧만 환불한다(순비용 = 성공 파일). 프리미엄은 SPEND 행이 없어 자연히 no-op")
    void settle_refundsFailedFileCredits() {
        service.settle("m", "j1", 2);

        verify(creditService).refundJob("m", "j1", 2);
    }
}
