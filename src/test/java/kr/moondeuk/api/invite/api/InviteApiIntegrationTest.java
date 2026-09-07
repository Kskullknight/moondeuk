package kr.moondeuk.api.invite.api;

import kr.moondeuk.api.member.application.MemberPurgeService;
import kr.moondeuk.api.support.AbstractApiIntegrationTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.matchesPattern;
import static org.hamcrest.Matchers.startsWith;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class InviteApiIntegrationTest extends AbstractApiIntegrationTest {

    @Autowired
    JdbcTemplate jdbcTemplate;

    @Autowired
    MemberPurgeService memberPurgeService;

    private String uniqueSubject() {
        return "invite-" + UUID.randomUUID();
    }

    private String myCode(String token) throws Exception {
        String body = mockMvc.perform(get("/api/invites/me")
                        .header("Authorization", "Bearer " + token))
                .andReturn().getResponse().getContentAsString();
        return com.jayway.jsonpath.JsonPath.read(body, "$.code");
    }

    private org.springframework.test.web.servlet.ResultActions redeem(String token, String code) throws Exception {
        return mockMvc.perform(post("/api/invites/redeem")
                .header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"code\":\"" + code + "\"}"));
    }

    @Test
    void 내_초대_정보를_처음_조회하면_코드가_발급된다() throws Exception {
        String token = login(uniqueSubject());

        mockMvc.perform(get("/api/invites/me")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code", matchesPattern("[23456789ABCDEFGHJKMNPQRSTUVWXYZ]{8}")))
                .andExpect(jsonPath("$.shareUrl", startsWith("http")))
                .andExpect(jsonPath("$.invitedCount").value(0))
                .andExpect(jsonPath("$.invitableUntil").exists())
                .andExpect(jsonPath("$.canInvite").value(true));
    }

    @Test
    void 가입_1주일이_지난_회원은_초대_불가_상태를_반환한다() throws Exception {
        String subject = uniqueSubject();
        String token = login(subject);

        moveCreatedAtBack(subject, java.time.Duration.ofDays(8));

        mockMvc.perform(get("/api/invites/me")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.canInvite").value(false));
    }

    private void moveCreatedAtBack(String subject, java.time.Duration amount) {
        java.sql.Timestamp current = jdbcTemplate.queryForObject(
                "SELECT created_at FROM member WHERE external_subject = ?",
                java.sql.Timestamp.class,
                subject);
        java.time.Instant past = current.toInstant()
                .minus(amount)
                .truncatedTo(java.time.temporal.ChronoUnit.SECONDS);
        jdbcTemplate.update(
                "UPDATE member SET created_at = ? WHERE external_subject = ?",
                new java.sql.Timestamp(past.toEpochMilli()),
                subject);
    }

    @Test
    void 재조회해도_같은_코드를_반환한다() throws Exception {
        String token = login(uniqueSubject());

        String first = mockMvc.perform(get("/api/invites/me")
                        .header("Authorization", "Bearer " + token))
                .andReturn().getResponse().getContentAsString();

        mockMvc.perform(get("/api/invites/me")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(
                        com.jayway.jsonpath.JsonPath.<String>read(first, "$.code")));
    }

    @Test
    void 미인증_요청은_401이다() throws Exception {
        mockMvc.perform(get("/api/invites/me"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void 초대_코드로_귀속하면_초대자의_초대_수가_늘어난다() throws Exception {
        String inviterToken = login(uniqueSubject());
        String inviteeToken = login(uniqueSubject());
        String code = myCode(inviterToken);

        redeem(inviteeToken, code)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.redeemed").value(true));

        mockMvc.perform(get("/api/invites/me")
                        .header("Authorization", "Bearer " + inviterToken))
                .andExpect(jsonPath("$.invitedCount").value(1));
    }

    @Test
    void 없는_코드는_404다() throws Exception {
        String token = login(uniqueSubject());

        redeem(token, "NOPE9999")
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("INVITE_CODE_NOT_FOUND"));
    }

    @Test
    void 소프트_탈퇴한_초대자의_코드로_redeem하면_404다() throws Exception {
        String inviterToken = login(uniqueSubject());
        String code = myCode(inviterToken);

        // 초대자가 소프트 탈퇴(유예 기간 내 — purge 아님)
        mockMvc.perform(delete("/api/members/me")
                        .header("Authorization", "Bearer " + inviterToken))
                .andExpect(status().is2xxSuccessful());

        // 제3자 신규 가입자가 탈퇴한 초대자의 코드로 redeem 시도 → 404
        String newcomerToken = login(uniqueSubject());
        redeem(newcomerToken, code)
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("INVITE_CODE_NOT_FOUND"));
    }

    @Test
    void 자기_코드는_409다() throws Exception {
        String token = login(uniqueSubject());
        String code = myCode(token);

        redeem(token, code)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("SELF_INVITE"));
    }

    @Test
    void 이미_귀속된_회원은_409다() throws Exception {
        String inviterA = login(uniqueSubject());
        String inviterB = login(uniqueSubject());
        String invitee = login(uniqueSubject());

        redeem(invitee, myCode(inviterA)).andExpect(status().isCreated());
        redeem(invitee, myCode(inviterB))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ALREADY_REDEEMED"));
    }

    @Test
    void 맞초대는_409다() throws Exception {
        String a = login(uniqueSubject());
        String b = login(uniqueSubject());

        // A가 B의 코드로 귀속 성공 후, B가 A의 코드로 역방향 귀속 시도 → 차단(DEV-476)
        redeem(a, myCode(b)).andExpect(status().isCreated());
        redeem(b, myCode(a))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("MUTUAL_INVITE"));

        // 역방향 시도는 초대 수에 반영되지 않는다
        mockMvc.perform(get("/api/invites/me")
                        .header("Authorization", "Bearer " + a))
                .andExpect(jsonPath("$.invitedCount").value(0));
        mockMvc.perform(get("/api/invites/me")
                        .header("Authorization", "Bearer " + b))
                .andExpect(jsonPath("$.invitedCount").value(1));
    }

    @Test
    void 가입_1주일이_지나면_403이다() throws Exception {
        String inviterToken = login(uniqueSubject());
        String inviteeSubject = uniqueSubject();
        String inviteeToken = login(inviteeSubject);

        moveCreatedAtBack(inviteeSubject, java.time.Duration.ofDays(8));

        redeem(inviteeToken, myCode(inviterToken))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("REDEEM_WINDOW_EXPIRED"));
    }

    @Test
    void 가입_1주일_이내면_등록된다() throws Exception {
        String inviterToken = login(uniqueSubject());
        String inviteeSubject = uniqueSubject();
        String inviteeToken = login(inviteeSubject);

        moveCreatedAtBack(inviteeSubject, java.time.Duration.ofDays(6));

        redeem(inviteeToken, myCode(inviterToken))
                .andExpect(status().isCreated());
    }

    @Test
    void 탈퇴_후_유예기간_내_재가입해도_다시_귀속되지_않는다() throws Exception {
        String inviterA = login(uniqueSubject());
        String inviterB = login(uniqueSubject());
        String inviteeSubject = uniqueSubject();
        String inviteeToken = login(inviteeSubject);

        redeem(inviteeToken, myCode(inviterA)).andExpect(status().isCreated());

        mockMvc.perform(delete("/api/members/me")
                        .header("Authorization", "Bearer " + inviteeToken))
                .andExpect(status().is2xxSuccessful());

        // 탈퇴 상태 재로그인은 자동 복구가 아니다(DEV-386) — deleted=true 토큰으로 명시적 복구 후 진행
        String reloginToken = loginKeepingSeed(inviteeSubject);
        mockMvc.perform(patch("/api/members/me/restore")
                        .header("Authorization", "Bearer " + reloginToken))
                .andExpect(status().is2xxSuccessful());

        redeem(reloginToken, myCode(inviterB))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ALREADY_REDEEMED"));
    }

    @Test
    void purge_후에도_같은_소셜_계정은_다시_귀속되지_않고_기록은_익명화된다() throws Exception {
        String inviterToken = login(uniqueSubject());
        String inviteeSubject = uniqueSubject();
        String inviteeToken = login(inviteeSubject);
        String inviteeMemberId = subjectOf(inviteeToken);

        redeem(inviteeToken, myCode(inviterToken)).andExpect(status().isCreated());

        // 탈퇴 → 유예 경과로 세팅 → purge
        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .delete("/api/members/me")
                        .header("Authorization", "Bearer " + inviteeToken))
                .andExpect(status().is2xxSuccessful());
        jdbcTemplate.update(
                "UPDATE member SET deleted_at = ? WHERE member_id = ?",
                java.sql.Timestamp.from(java.time.Instant.now().minus(java.time.Duration.ofDays(31))),
                inviteeMemberId);
        memberPurgeService.purgeMember(inviteeMemberId, java.time.Instant.now().minus(java.time.Duration.ofDays(30)));

        // 기록은 남고 invitee만 익명화
        Long remaining = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM invite_redemption WHERE invitee_member_id = ?", Long.class, inviteeMemberId);
        assertThat(remaining).isZero();
        Long anonymized = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM invite_redemption WHERE invitee_member_id IS NULL", Long.class);
        assertThat(anonymized).isGreaterThanOrEqualTo(1);

        // 같은 소셜 계정으로 재가입(새 member row) 후 다른 코드로 재귀속 시도 → 차단
        String inviterB = login(uniqueSubject());
        String rejoinedToken = login(inviteeSubject);
        redeem(rejoinedToken, myCode(inviterB))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ALREADY_REDEEMED"));
    }

    @Test
    void 초대자가_purge되면_초대_코드는_삭제된다() throws Exception {
        String inviterSubject = uniqueSubject();
        String inviterToken = login(inviterSubject);
        String inviterMemberId = subjectOf(inviterToken);
        String code = myCode(inviterToken);

        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .delete("/api/members/me")
                        .header("Authorization", "Bearer " + inviterToken))
                .andExpect(status().is2xxSuccessful());
        jdbcTemplate.update(
                "UPDATE member SET deleted_at = ? WHERE member_id = ?",
                java.sql.Timestamp.from(java.time.Instant.now().minus(java.time.Duration.ofDays(31))),
                inviterMemberId);
        memberPurgeService.purgeMember(inviterMemberId, java.time.Instant.now().minus(java.time.Duration.ofDays(30)));

        Long codeCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM invite_code WHERE member_id = ?", Long.class, inviterMemberId);
        assertThat(codeCount).isZero();

        // 삭제된 코드로 신규 가입자가 redeem 시도 → 404
        String newcomer = login(uniqueSubject());
        redeem(newcomer, code).andExpect(status().isNotFound());
    }
}
