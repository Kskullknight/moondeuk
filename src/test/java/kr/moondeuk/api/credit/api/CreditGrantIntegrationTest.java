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
    void 가입하면_기본_지급_30크레딧으로_시작한다() throws Exception {
        String token = login(uniqueSubject());

        assertThat(balanceOf(token)).isEqualTo(30);
    }

    @Test
    void 초대_귀속되면_초대자_피초대자_모두_30씩_적립된다() throws Exception {
        String inviter = login(uniqueSubject());
        String invitee = login(uniqueSubject());

        redeem(invitee, myCode(inviter));

        assertThat(balanceOf(inviter)).isEqualTo(60); // 가입 30 + 초대 30 (2026-10 개편)
        assertThat(balanceOf(invitee)).isEqualTo(60);
    }

    @Test
    void 맞초대는_차단되어_이중_적립되지_않는다() throws Exception {
        String a = login(uniqueSubject());
        String b = login(uniqueSubject());

        redeem(a, myCode(b));
        // B가 A의 코드로 역방향 귀속 시도 → 409, 크레딧 변화 없음(DEV-476)
        mockMvc.perform(post("/api/invites/redeem")
                        .header("Authorization", "Bearer " + b)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"code\":\"" + myCode(a) + "\"}"))
                .andExpect(status().isConflict());

        assertThat(balanceOf(a)).isEqualTo(60); // 가입 30 + 피초대 30
        assertThat(balanceOf(b)).isEqualTo(60); // 가입 30 + 초대자 30 — 역방향 보상 없음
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

        assertThat(balanceOf(inviter)).isEqualTo(30 + 10 * 30); // 가입 30 + 상한 10명 × 30
        assertThat(balanceOf(lastInvitee)).isEqualTo(60);        // 11번째 피초대자도 정상 지급
    }

    @Test
    void 초대자_상한은_동시_귀속에도_초과되지_않는다() throws Exception {
        String inviter = login(uniqueSubject());
        String code = myCode(inviter);

        // 상한(10) 직전인 9명까지 순차 귀속
        for (int i = 0; i < 9; i++) {
            redeem(login(uniqueSubject()), code);
        }

        // 상한 경계에서 2건을 동시에 귀속 — 락이 없으면 둘 다 count=9<10 을 읽어 11명분이 지급된다
        String a = login(uniqueSubject());
        String b = login(uniqueSubject());
        var latch = new java.util.concurrent.CountDownLatch(1);
        var pool = java.util.concurrent.Executors.newFixedThreadPool(2);
        try {
            var f1 = pool.submit(() -> {
                latch.await();
                redeem(a, code);
                return null;
            });
            var f2 = pool.submit(() -> {
                latch.await();
                redeem(b, code);
                return null;
            });
            latch.countDown();
            f1.get();
            f2.get();
        } finally {
            pool.shutdownNow();
        }

        // 상한 10명 정확히 — 동시 귀속에도 초과 지급이 없어야 한다
        assertThat(balanceOf(inviter)).isEqualTo(30 + 10 * 30); // 가입 30 + 상한 10명 × 30
    }

    @Test
    void purge되면_크레딧_잔액과_원장이_삭제된다() throws Exception {
        String subject = uniqueSubject();
        String token = login(subject);
        String memberId = subjectOf(token);
        assertThat(balanceOf(token)).isEqualTo(30);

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
