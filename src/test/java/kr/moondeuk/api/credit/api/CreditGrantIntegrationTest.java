package kr.moondeuk.api.credit.api;

import kr.moondeuk.api.member.application.MemberPurgeService;
import kr.moondeuk.api.support.AbstractApiIntegrationTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class CreditGrantIntegrationTest extends AbstractApiIntegrationTest {

    @Autowired
    JdbcTemplate jdbcTemplate;

    @Autowired
    MemberPurgeService memberPurgeService;

    private String uniqueSubject() {
        return "credit-" + UUID.randomUUID();
    }

    private int balanceOf(String token) throws Exception {
        String memberId = subjectOf(token);
        Integer balance = jdbcTemplate.queryForObject(
                "SELECT balance FROM member_credit WHERE member_id = ?", Integer.class, memberId);
        return balance == null ? 0 : balance;
    }

    private String myCode(String token) throws Exception {
        String body = mockMvc.perform(get("/api/invites/me")
                        .header("Authorization", "Bearer " + token))
                .andReturn().getResponse().getContentAsString();
        return com.jayway.jsonpath.JsonPath.read(body, "$.code");
    }

    private void redeem(String token, String code) throws Exception {
        mockMvc.perform(post("/api/invites/redeem")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"code\":\"" + code + "\"}"))
                .andExpect(status().isCreated());
    }

    @Test
    void 가입하면_보너스_5크레딧으로_시작한다() throws Exception {
        String token = login(uniqueSubject());

        assertThat(balanceOf(token)).isEqualTo(5);
    }

    @Test
    void 초대_귀속되면_초대자_피초대자_모두_5씩_적립된다() throws Exception {
        String inviter = login(uniqueSubject());
        String invitee = login(uniqueSubject());

        redeem(invitee, myCode(inviter));

        assertThat(balanceOf(inviter)).isEqualTo(10); // 가입 5 + 초대 5
        assertThat(balanceOf(invitee)).isEqualTo(10);
    }

    @Test
    void 초대자_보상은_10명까지만_피초대자는_계속_받는다() throws Exception {
        String inviter = login(uniqueSubject());
        String code = myCode(inviter);

        String lastInvitee = null;
        for (int i = 0; i < 11; i++) {
            lastInvitee = login(uniqueSubject());
            redeem(lastInvitee, code);
        }

        assertThat(balanceOf(inviter)).isEqualTo(5 + 10 * 5); // 가입 5 + 상한 10명 × 5
        assertThat(balanceOf(lastInvitee)).isEqualTo(10);      // 11번째 피초대자도 정상 지급
    }

    @Test
    void purge되면_크레딧_잔액과_원장이_삭제된다() throws Exception {
        String subject = uniqueSubject();
        String token = login(subject);
        String memberId = subjectOf(token);
        assertThat(balanceOf(token)).isEqualTo(5);

        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .delete("/api/members/me")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().is2xxSuccessful());
        jdbcTemplate.update(
                "UPDATE member SET deleted_at = ? WHERE member_id = ?",
                java.sql.Timestamp.from(java.time.Instant.now().minus(java.time.Duration.ofDays(31))),
                memberId);
        memberPurgeService.purgeMember(memberId, java.time.Instant.now().minus(java.time.Duration.ofDays(30)));

        Long creditRows = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM member_credit WHERE member_id = ?", Long.class, memberId);
        Long ledgerRows = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM credit_transaction WHERE member_id = ?", Long.class, memberId);
        assertThat(creditRows).isZero();
        assertThat(ledgerRows).isZero();
    }
}
