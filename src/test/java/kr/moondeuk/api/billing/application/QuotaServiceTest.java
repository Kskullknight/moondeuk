package kr.moondeuk.api.billing.application;

import kr.moondeuk.api.billing.domain.repository.GenerationUsageRepository;
import kr.moondeuk.api.billing.exception.GenerationQuotaExceededException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

// 무료 회원은 크레딧(credit 모듈)으로 게이트된다 — 월쿼터는 구독 회원 전용.
class QuotaServiceTest {

    private final GenerationUsageRepository usageRepository = mock(GenerationUsageRepository.class);
    private final BillingProperties properties = new BillingProperties(
            new BillingProperties.RevenueCatProperties("token"),
            new BillingProperties.QuotaProperties(15),
            new BillingProperties.CreditPackProperties("moondeuk_credit_10", 10));
    private final QuotaService quotaService = new QuotaService(usageRepository, properties);

    @Test
    @DisplayName("사용+요청이 구독 한도 이내면 통과")
    void withinLimit_allowed() {
        when(usageRepository.findFileCount(anyString(), any())).thenReturn(13);

        assertThatCode(() -> quotaService.checkGenerationAllowed("m", 2)).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("요청 파일 수가 잔여 한도를 넘으면 시작 전에 차단")
    void overLimit_blocked() {
        when(usageRepository.findFileCount(anyString(), any())).thenReturn(13);

        assertThatThrownBy(() -> quotaService.checkGenerationAllowed("m", 3))
                .isInstanceOf(GenerationQuotaExceededException.class);
    }

    @Test
    @DisplayName("프리미엄 쿼터 현황 — 한도·사용량·잔여")
    void premiumStatus() {
        when(usageRepository.findFileCount(anyString(), any())).thenReturn(12);

        var status = quotaService.premiumStatus("m");

        assertThat(status.limit()).isEqualTo(15);
        assertThat(status.used()).isEqualTo(12);
        assertThat(status.remaining()).isEqualTo(3);
    }
}
