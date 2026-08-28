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
    @DisplayName("사용+요청이 결제 주기 한도 이내면 쿼터로 감당 가능")
    void withinLimit_hasCapacity() {
        subscribedUntil(EXPIRES_AT);
        when(usageRepository.findFileCount("m", PERIOD_KEY)).thenReturn(13);

        assertThat(quotaService.hasCapacity("m", 2)).isTrue();
    }

    @Test
    @DisplayName("요청 파일 수가 잔여 한도를 넘으면 감당 불가 — 팩 크레딧 폴백 대상")
    void overLimit_noCapacity() {
        subscribedUntil(EXPIRES_AT);
        when(usageRepository.findFileCount("m", PERIOD_KEY)).thenReturn(13);

        assertThat(quotaService.hasCapacity("m", 3)).isFalse();
    }

    @Test
    @DisplayName("갱신으로 만료 시각이 바뀌면 새 기간 키를 읽어 한도가 리셋된다(결제일 회수 후 갱신)")
    void renewal_resetsUsageByPeriodKey() {
        Instant renewedExpiresAt = Instant.parse("2026-10-25T03:00:00Z");
        subscribedUntil(renewedExpiresAt);
        when(usageRepository.findFileCount("m", PERIOD_KEY)).thenReturn(15);
        when(usageRepository.findFileCount("m", String.valueOf(renewedExpiresAt.toEpochMilli()))).thenReturn(0);

        assertThat(quotaService.hasCapacity("m", 15)).isTrue();
    }

    @Test
    @DisplayName("구독 행이 없으면 쿼터 불가 — 크레딧 선차감이 안전망")
    void noSubscriptionRow_noCapacity() {
        when(subscriptionRepository.findById("m")).thenReturn(Optional.empty());

        assertThat(quotaService.hasCapacity("m", 1)).isFalse();
        verify(usageRepository, never()).findFileCount(anyString(), anyString());
    }

    @Test
    @DisplayName("적립은 현재 결제 기간 키로 기록된다")
    void recordFilesProcessed_usesCurrentPeriodKey() {
        subscribedUntil(EXPIRES_AT);

        quotaService.recordFilesProcessed("m", 2);

        verify(usageRepository).addFileCount("m", PERIOD_KEY, 2);
    }

    @Test
    @DisplayName("구독 행이 없으면 적립을 건너뛴다")
    void recordFilesProcessed_noSubscription_skips() {
        when(subscriptionRepository.findById("m")).thenReturn(Optional.empty());

        quotaService.recordFilesProcessed("m", 2);

        verify(usageRepository, never()).addFileCount(anyString(), anyString(), anyInt());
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
