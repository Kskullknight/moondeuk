package kr.moondeuk.api.billing.application;

import kr.moondeuk.api.billing.domain.MemberSubscription;
import kr.moondeuk.api.billing.domain.repository.GenerationUsageRepository;
import kr.moondeuk.api.billing.domain.repository.MemberSubscriptionRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

// 무료 회원은 크레딧(credit 모듈)으로 게이트된다 — 결제 주기 한도는 구독 회원 전용.
class QuotaServiceTest {

    private static final Instant EXPIRES_AT = Instant.parse("2026-09-25T03:00:00Z");
    private static final String PERIOD_KEY = String.valueOf(EXPIRES_AT.toEpochMilli());

    private final GenerationUsageRepository usageRepository = mock(GenerationUsageRepository.class);
    private final MemberSubscriptionRepository subscriptionRepository = mock(MemberSubscriptionRepository.class);
    private final BillingProperties properties = new BillingProperties(
            new BillingProperties.RevenueCatProperties("token", null),
            new BillingProperties.QuotaProperties(15),
            new BillingProperties.CreditPackProperties("moondeuk_credit_10", 10));
    private final QuotaService quotaService = new QuotaService(usageRepository, subscriptionRepository, properties);

    private void subscribedUntil(Instant expiresAt) {
        when(subscriptionRepository.findById("m")).thenReturn(Optional.of(
                MemberSubscription.of("m", "premium", "PLAY_STORE", "SANDBOX", expiresAt)));
    }

    @Test
    @DisplayName("예약 — 현재 결제 기간 키와 한도로 리포지토리에 위임하고 결과를 그대로 반환")
    void tryReserve_delegatesWithPeriodKeyAndLimit() {
        subscribedUntil(EXPIRES_AT);
        when(usageRepository.tryReserve("m", PERIOD_KEY, 2, 15)).thenReturn(true);

        assertThat(quotaService.tryReserve("m", 2)).isTrue();
    }

    @Test
    @DisplayName("예약 실패(한도 초과) — 리포지토리 false를 그대로 반환(팩 크레딧 폴백 대상)")
    void tryReserve_overLimit_returnsFalse() {
        subscribedUntil(EXPIRES_AT);
        when(usageRepository.tryReserve("m", PERIOD_KEY, 3, 15)).thenReturn(false);

        assertThat(quotaService.tryReserve("m", 3)).isFalse();
    }

    @Test
    @DisplayName("갱신으로 만료 시각이 바뀌면 새 기간 키로 예약한다(결제일 회수 후 갱신)")
    void tryReserve_afterRenewal_usesNewPeriodKey() {
        Instant renewedExpiresAt = Instant.parse("2026-10-25T03:00:00Z");
        String renewedKey = String.valueOf(renewedExpiresAt.toEpochMilli());
        subscribedUntil(renewedExpiresAt);
        when(usageRepository.tryReserve("m", renewedKey, 15, 15)).thenReturn(true);

        assertThat(quotaService.tryReserve("m", 15)).isTrue();
    }

    @Test
    @DisplayName("구독 행이 없으면 예약 불가 — 크레딧 선차감이 안전망")
    void tryReserve_noSubscriptionRow_returnsFalse() {
        when(subscriptionRepository.findById("m")).thenReturn(Optional.empty());

        assertThat(quotaService.tryReserve("m", 1)).isFalse();
        verify(usageRepository, never()).tryReserve(anyString(), anyString(), anyInt(), anyInt());
    }

    @Test
    @DisplayName("예약 해제 — 현재 결제 기간 키로 실패분을 되돌린다")
    void release_usesCurrentPeriodKey() {
        subscribedUntil(EXPIRES_AT);

        quotaService.release("m", 2);

        verify(usageRepository).releaseFileCount("m", PERIOD_KEY, 2);
    }

    @Test
    @DisplayName("예약 해제 — 해제할 파일이 0이면 아무것도 하지 않는다")
    void release_zero_noop() {
        quotaService.release("m", 0);

        verify(usageRepository, never()).releaseFileCount(anyString(), anyString(), anyInt());
        verify(subscriptionRepository, never()).findById(anyString());
    }

    @Test
    @DisplayName("레거시 적립은 현재 결제 기간 키로 기록된다")
    void recordFilesProcessed_usesCurrentPeriodKey() {
        subscribedUntil(EXPIRES_AT);

        quotaService.recordFilesProcessed("m", 2);

        verify(usageRepository).addFileCount("m", PERIOD_KEY, 2);
    }

    @Test
    @DisplayName("프리미엄 쿼터 현황 — 한도·사용량·잔여")
    void premiumStatus() {
        subscribedUntil(EXPIRES_AT);
        when(usageRepository.findFileCount("m", PERIOD_KEY)).thenReturn(12);

        var status = quotaService.premiumStatus("m");

        assertThat(status.limit()).isEqualTo(15);
        assertThat(status.used()).isEqualTo(12);
        assertThat(status.remaining()).isEqualTo(3);
    }
}
