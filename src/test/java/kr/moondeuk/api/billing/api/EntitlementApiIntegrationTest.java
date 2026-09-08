package kr.moondeuk.api.billing.api;

import kr.moondeuk.api.support.AbstractApiIntegrationTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.UUID;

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
    void 무료_회원_entitlement은_잔액만_있고_월쿼터는_null이다() throws Exception {
        String token = login(uniqueSubject());

        mockMvc.perform(get("/api/members/me/entitlement")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.tier").value("free"))
                .andExpect(jsonPath("$.credit.balance").value(6))
                .andExpect(jsonPath("$.monthlyQuota").value(org.hamcrest.Matchers.nullValue()));
    }

    @Test
    void 구독_회원_entitlement은_월쿼터가_함께_내려온다() throws Exception {
        String token = login(uniqueSubject());
        String memberId = subjectOf(token);
        jdbcTemplate.update("""
                INSERT INTO member_subscription (member_id, entitlement, store, environment, expires_at, updated_at)
                VALUES (?, 'premium', 'PLAY_STORE', 'SANDBOX', DATE_ADD(NOW(), INTERVAL 1 DAY), NOW())
                """, memberId);

        mockMvc.perform(get("/api/members/me/entitlement")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.tier").value("premium"))
                .andExpect(jsonPath("$.credit.balance").value(6))
                .andExpect(jsonPath("$.monthlyQuota.limit").value(10))
                .andExpect(jsonPath("$.monthlyQuota.used").value(0))
                .andExpect(jsonPath("$.monthlyQuota.remaining").value(10));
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
                .andExpect(jsonPath("$.balance").value(11)) // 기본 지급 6 + 피초대 5
                .andExpect(jsonPath("$.transactions.length()").value(2))
                .andExpect(jsonPath("$.transactions[0].type").value("INVITE_INVITEE"))
                .andExpect(jsonPath("$.transactions[0].amount").value(5))
                .andExpect(jsonPath("$.transactions[1].type").value("SIGNUP"))
                .andExpect(jsonPath("$.transactions[1].amount").value(6));
    }

    @Test
    void 미인증_entitlement_요청은_401이다() throws Exception {
        mockMvc.perform(get("/api/members/me/entitlement"))
                .andExpect(status().isUnauthorized());
    }
}
