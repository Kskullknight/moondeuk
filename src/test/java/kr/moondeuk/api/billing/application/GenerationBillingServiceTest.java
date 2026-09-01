package kr.moondeuk.api.billing.application;

import kr.moondeuk.api.billing.domain.ChargeMethod;
import kr.moondeuk.api.credit.application.CreditService;
import kr.moondeuk.api.credit.domain.CreditTransactionType;
import kr.moondeuk.api.credit.exception.InsufficientCreditException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;

class GenerationBillingServiceTest {

    private final SubscriptionService subscriptionService = mock(SubscriptionService.class);
    private final QuotaService quotaService = mock(QuotaService.class);
    private final CreditService creditService = mock(CreditService.class);
    private final GenerationBillingService service =
            new GenerationBillingService(subscriptionService, quotaService, creditService);

    @Test
    @DisplayName("구독 회원 과금 — 월쿼터 예약에 성공하면 QUOTA, 크레딧은 건드리지 않는다")
    void charge_premium_reservesQuota() {
        when(subscriptionService.isPremium("m")).thenReturn(true);
        when(quotaService.tryReserve("m", 3)).thenReturn(true);

        assertThat(service.charge("m", 3)).isEqualTo(ChargeMethod.QUOTA);

        verifyNoInteractions(creditService);
    }

    @Test
    @DisplayName("구독 회원 쿼터 소진(예약 실패) — 팩 크레딧 선차감으로 폴백(약관 제5조의2③)")
    void charge_premium_quotaExhausted_fallsBackToCredit() {
        when(subscriptionService.isPremium("m")).thenReturn(true);
        when(quotaService.tryReserve("m", 3)).thenReturn(false);

        assertThat(service.charge("m", 3)).isEqualTo(ChargeMethod.CREDIT);

        verify(creditService).spend("m", 3);
    }

    @Test
    @DisplayName("구독 회원 쿼터 소진 + 크레딧 부족 — INSUFFICIENT_CREDIT 그대로 전파")
    void charge_premium_quotaExhausted_insufficientCredit_propagates() {
        when(subscriptionService.isPremium("m")).thenReturn(true);
        when(quotaService.tryReserve("m", 3)).thenReturn(false);
        doThrow(new InsufficientCreditException(0, 3)).when(creditService).spend("m", 3);

        assertThatThrownBy(() -> service.charge("m", 3))
                .isInstanceOf(InsufficientCreditException.class);
    }

    @Test
    @DisplayName("무료 회원 과금 — 크레딧 선차감 후 CREDIT")
    void charge_free_spendsCredit() {
        when(subscriptionService.isPremium("m")).thenReturn(false);

        assertThat(service.charge("m", 3)).isEqualTo(ChargeMethod.CREDIT);

        verify(creditService).spend("m", 3);
        verify(quotaService, never()).tryReserve(anyString(), anyInt());
    }

    @Test
    @DisplayName("QUOTA 잡 저장 실패 — 예약을 해제한다")
    void cancelCharge_quota_releasesReservation() {
        service.cancelCharge("m", ChargeMethod.QUOTA, 3);

        verify(quotaService).release("m", 3);
        verifyNoInteractions(creditService);
    }

    @Test
    @DisplayName("CREDIT 잡 저장 실패 — 선차감 크레딧을 복구한다")
    void cancelCharge_credit_refunds() {
        service.cancelCharge("m", ChargeMethod.CREDIT, 3);

        verify(creditService).refundCharge("m", 3);
        verify(quotaService, never()).release(anyString(), anyInt());
    }

    @Test
    @DisplayName("무료 회원 잔액 부족 — 예외 그대로 전파")
    void charge_free_insufficient_propagates() {
        when(subscriptionService.isPremium("m")).thenReturn(false);
        doThrow(new InsufficientCreditException(1, 3)).when(creditService).spend("m", 3);

        assertThatThrownBy(() -> service.charge("m", 3))
                .isInstanceOf(InsufficientCreditException.class);
    }

    @Test
    @DisplayName("QUOTA 정산 — 실패 파일분 예약을 해제한다(순소비 = 성공 파일)")
    void settle_quota_releasesFailed() {
        service.settle("m", ChargeMethod.QUOTA, "job-1", 3, 2);

        verify(quotaService).release("m", 1);
        verify(quotaService, never()).recordFilesProcessed(anyString(), anyInt());
        verifyNoInteractions(creditService);
    }

    @Test
    @DisplayName("QUOTA 정산 — 전부 실패면 예약 전량 해제")
    void settle_quota_allFailed_releasesAll() {
        service.settle("m", ChargeMethod.QUOTA, "job-1", 3, 0);

        verify(quotaService).release("m", 3);
    }

    @Test
    @DisplayName("정산 — chargeMethod null(배포 전 잡)은 예약 없이 시작됐으므로 성공 파일만 적립")
    void settle_legacyNull_recordsSucceeded() {
        service.settle("m", null, "job-1", 3, 3);

        verify(quotaService).recordFilesProcessed("m", 3);
        verify(quotaService, never()).release(anyString(), anyInt());
    }

    @Test
    @DisplayName("CREDIT 정산 — 실패 파일 수만큼 잡 멱등 키로 환불")
    void settle_credit_refundsFailed() {
        service.settle("m", ChargeMethod.CREDIT, "job-1", 3, 1);

        verify(creditService).grant("m", CreditTransactionType.GENERATION_REFUND, "job:job-1", 2);
        verify(quotaService, never()).release(anyString(), anyInt());
    }

    @Test
    @DisplayName("CREDIT 정산 — 전부 성공이면 환불 없음")
    void settle_credit_allSucceeded_noRefund() {
        service.settle("m", ChargeMethod.CREDIT, "job-1", 3, 3);

        verify(creditService, never()).grant(anyString(), any(), anyString(), anyInt());
    }
}
