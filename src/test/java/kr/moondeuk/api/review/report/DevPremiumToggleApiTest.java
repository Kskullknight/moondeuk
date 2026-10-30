package kr.moondeuk.api.review.report;

import java.time.Duration;
import java.time.Instant;

import kr.moondeuk.api.billing.application.SubscriptionService;
import kr.moondeuk.api.billing.domain.MemberSubscription;
import kr.moondeuk.api.billing.domain.repository.MemberSubscriptionRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 재생성 워크벤치 dev 프리미엄 토글(GET/PUT /api/dev/workbench/regen/premium).
 * 테스트 프로퍼티는 app.dev-api.premium-toggle.enabled=true — 꺼진 경우는 DevPremiumToggleDisabledApiTest.
 */
class DevPremiumToggleApiTest extends ReportApiTestSupport {

    @Autowired
    SubscriptionService subscriptionService;

    @Autowired
    MemberSubscriptionRepository subscriptionRepository;

    private ResultActions toggle(String token, boolean enabled) throws Exception {
        return mockMvc.perform(put("/api/dev/workbench/regen/premium")
                .header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"enabled\":" + enabled + "}"));
    }

    private ResultActions premiumStatus(String token) throws Exception {
        return mockMvc.perform(get("/api/dev/workbench/regen/premium")
                .header("Authorization", "Bearer " + token));
    }

    @Test
    void 켜면_30일_구독이_생기고_isPremium_true() throws Exception {
        String token = login("prem-toggle-on");
        String memberId = subjectOf(token);

        toggle(token, true)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.premium").value(true))
                .andExpect(jsonPath("$.store").value("DEV_TOGGLE"));

        assertThat(subscriptionService.isPremium(memberId)).isTrue();
        MemberSubscription subscription = subscriptionRepository.findById(memberId).orElseThrow();
        assertThat(subscription.getExpiresAt()).isAfter(Instant.now().plus(Duration.ofDays(29)));
    }

    @Test
    void 끄면_만료만_시키고_행은_남긴다() throws Exception {
        String token = login("prem-toggle-off");
        String memberId = subjectOf(token);
        toggle(token, true).andExpect(status().isOk());

        toggle(token, false)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.premium").value(false));

        assertThat(subscriptionRepository.findById(memberId)).isPresent();
        assertThat(subscriptionService.isPremium(memberId)).isFalse();
    }

    @Test
    void GET_은_현재_상태를_돌려준다() throws Exception {
        String token = login("prem-toggle-get");

        premiumStatus(token)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.premium").value(false))
                .andExpect(jsonPath("$.expiresAt").value(nullValue()));
    }

    @Test
    void 인증_없으면_401() throws Exception {
        mockMvc.perform(get("/api/dev/workbench/regen/premium")).andExpect(status().isUnauthorized());
    }
}
