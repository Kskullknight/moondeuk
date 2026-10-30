package kr.moondeuk.api.billing.api.dto;

import kr.moondeuk.api.billing.application.EntitlementService.Entitlement;
import kr.moondeuk.api.credit.domain.CreditBalances;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class EntitlementResponseTest {

    // 출시된 Android(1.5.0·2.0)는 "premium && monthlyQuota != null" 일 때만 구독 화면을 그린다 —
    // null 이면 구독자에게 무료 화면이 뜬다. 무제한 전환 후에도 프리미엄엔 0 게이지를 채워 보낸다.
    @Test
    void 프리미엄_회원은_monthlyQuota가_0으로_채워진다() {
        EntitlementResponse response = EntitlementResponse.from(new Entitlement(true, new CreditBalances(0, 30)));

        assertThat(response.monthlyQuota()).isEqualTo(new EntitlementResponse.MonthlyQuota(0, 0, 0));
    }

    @Test
    void 무료_회원은_monthlyQuota가_null이다() {
        EntitlementResponse response = EntitlementResponse.from(new Entitlement(false, new CreditBalances(0, 30)));

        assertThat(response.monthlyQuota()).isNull();
    }
}
