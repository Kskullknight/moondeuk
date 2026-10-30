package kr.moondeuk.api.billing.api;

import kr.moondeuk.api.support.AbstractApiIntegrationTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class EntitlementApiIntegrationTest extends AbstractApiIntegrationTest {

    @Autowired
    JdbcTemplate jdbcTemplate;

    private String uniqueSubject() {
        return "entitlement-" + UUID.randomUUID();
    }

    @Test
    void 무료_회원_entitlement은_구독_크레딧이_0이고_가입_보너스는_유효기간_없는_크레딧이다() throws Exception {
        String token = login(uniqueSubject());

        mockMvc.perform(get("/api/members/me/entitlement")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.tier").value("free"))
                .andExpect(jsonPath("$.credit.subscription").value(0))
                .andExpect(jsonPath("$.credit.purchased").value(30))
                .andExpect(jsonPath("$.credit.total").value(30))
                // 구버전 앱 호환 — balance 는 종전 의미(유효기간 없는 크레딧), 무료 회원 monthlyQuota 는 null
                .andExpect(jsonPath("$.credit.balance").value(30))
                .andExpect(jsonPath("$.monthlyQuota").value(org.hamcrest.Matchers.nullValue()));
    }

    // 2026-10 개편 — 구독 혜택은 크레딧이 아니라 무제한 생성. 웹훅은 tier 만 바꾸고 크레딧을 건드리지 않는다.
    @Test
    void 구독_결제_웹훅은_tier만_premium으로_바꾸고_크레딧은_지급하지_않는다() throws Exception {
        String token = login(uniqueSubject());
        String memberId = subjectOf(token);
        String eventId = "evt-" + UUID.randomUUID();

        webhook(eventId, "INITIAL_PURCHASE", memberId, daysFromNow(30));
        webhook(eventId, "INITIAL_PURCHASE", memberId, daysFromNow(30)); // RevenueCat 재전송

        mockMvc.perform(get("/api/members/me/entitlement")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.tier").value("premium"))
                .andExpect(jsonPath("$.credit.subscription").value(0))
                .andExpect(jsonPath("$.credit.purchased").value(30))
                .andExpect(jsonPath("$.credit.total").value(30))
                .andExpect(jsonPath("$.credit.balance").value(30))
                // 구버전 앱 호환 게이지 — 프리미엄은 0 게이지(null 이면 Android 가 무료 화면을 그린다)
                .andExpect(jsonPath("$.monthlyQuota.limit").value(0))
                .andExpect(jsonPath("$.monthlyQuota.used").value(0))
                .andExpect(jsonPath("$.monthlyQuota.remaining").value(0));
    }

    @Test
    void 갱신과_만료_웹훅은_구독_상태만_바꾸고_크레딧_원장을_건드리지_않는다() throws Exception {
        String token = login(uniqueSubject());
        String memberId = subjectOf(token);
        webhook("evt-" + UUID.randomUUID(), "INITIAL_PURCHASE", memberId, daysFromNow(1));

        // 갱신 — 지급·소멸 없음(가입 보너스 30 그대로)
        webhook("evt-" + UUID.randomUUID(), "RENEWAL", memberId, daysFromNow(31));
        assertThat(balances(memberId)).containsExactly(0, 30);
        assertThat(ledger(memberId, "SUBSCRIPTION_EXPIRE")).isEmpty();
        assertThat(ledger(memberId, "SUBSCRIPTION_GRANT")).isEmpty();

        // 결제 없는 연장 — 구독 상태만 갱신
        webhook("evt-" + UUID.randomUUID(), "SUBSCRIPTION_EXTENDED", memberId, daysFromNow(40));
        assertThat(balances(memberId)).containsExactly(0, 30);

        // 만료 — tier 만 free 로, 크레딧은 그대로
        webhook("evt-" + UUID.randomUUID(), "EXPIRATION", memberId, daysFromNow(-1));
        assertThat(balances(memberId)).containsExactly(0, 30);
        mockMvc.perform(get("/api/members/me/entitlement")
                        .header("Authorization", "Bearer " + token))
                .andExpect(jsonPath("$.tier").value("free"))
                .andExpect(jsonPath("$.credit.total").value(30));
    }

    @Test
    void credits_조회는_잔액과_최신순_내역을_내려준다() throws Exception {
        String inviter = login(uniqueSubject());
        String invitee = login(uniqueSubject());
        String body = mockMvc.perform(get("/api/invites/me")
                        .header("Authorization", "Bearer " + inviter))
                .andReturn().getResponse().getContentAsString();
        String code = com.jayway.jsonpath.JsonPath.read(body, "$.code");
        mockMvc.perform(post("/api/invites/redeem")
                        .header("Authorization", "Bearer " + invitee)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"code\":\"" + code + "\"}"))
                .andExpect(status().isCreated());

        mockMvc.perform(get("/api/members/me/credits")
                        .header("Authorization", "Bearer " + invitee))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.balance").value(60)) // 기본 지급 30 + 피초대 30 (2026-10 개편)
                .andExpect(jsonPath("$.transactions.length()").value(2))
                .andExpect(jsonPath("$.transactions[0].type").value("INVITE_INVITEE"))
                .andExpect(jsonPath("$.transactions[0].bucket").value("PURCHASED"))
                .andExpect(jsonPath("$.transactions[0].amount").value(30))
                .andExpect(jsonPath("$.transactions[1].type").value("SIGNUP"))
                .andExpect(jsonPath("$.transactions[1].amount").value(30));
    }

    @Test
    void 미인증_entitlement_요청은_401이다() throws Exception {
        mockMvc.perform(get("/api/members/me/entitlement"))
                .andExpect(status().isUnauthorized());
    }

    private void webhook(String eventId, String type, String memberId, long expirationAtMs) throws Exception {
        mockMvc.perform(post("/api/webhooks/revenuecat")
                        .header("Authorization", "test-webhook-token")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"event": {"id": "%s", "type": "%s", "app_user_id": "%s",
                                  "entitlement_ids": ["premium"], "expiration_at_ms": %d,
                                  "product_id": "moondeuk_basic:monthly", "store": "PLAY_STORE",
                                  "environment": "SANDBOX"}}
                                """.formatted(eventId, type, memberId, expirationAtMs)))
                .andExpect(status().isOk());
    }

    private static long daysFromNow(int days) {
        return Instant.now().plus(days, ChronoUnit.DAYS).toEpochMilli();
    }

    // [subscription, purchased]
    private List<Integer> balances(String memberId) {
        return jdbcTemplate.queryForObject(
                "SELECT subscription_balance, balance FROM member_credit WHERE member_id = ?",
                (rs, rowNum) -> List.of(rs.getInt(1), rs.getInt(2)), memberId);
    }

    private List<Integer> ledger(String memberId, String type) {
        return jdbcTemplate.queryForList(
                "SELECT amount FROM credit_transaction WHERE member_id = ? AND type = ? ORDER BY id",
                Integer.class, memberId, type);
    }
}
