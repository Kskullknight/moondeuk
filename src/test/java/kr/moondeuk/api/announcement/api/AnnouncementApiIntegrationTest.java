package kr.moondeuk.api.announcement.api;

import com.jayway.jsonpath.JsonPath;
import kr.moondeuk.api.support.AbstractApiIntegrationTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 범용 인앱 공지 (DEV-619) — API 계약 기준 통합 테스트.
 *
 * <p>계약:
 * <ul>
 *   <li>GET  /api/members/me/announcements → 200, 미확인·audience 매칭 공지 [{id,title,body,createdAt}]</li>
 *   <li>POST /api/members/me/announcements/acknowledge {ids:[...]} → 200, 멱등</li>
 *   <li>POST /api/admin/announcements {audience,title,body} → allowlist 인가, 비관리자 403</li>
 * </ul>
 *
 * <p>DB는 전체 테스트가 공유하므로(싱글턴 컨테이너) 공지는 제목에 UUID를 넣어 식별하고,
 * 전역 개수 단언 대신 "내 공지가 보인다/안 보인다"로 검증한다.
 */
class AnnouncementApiIntegrationTest extends AbstractApiIntegrationTest {

    private static final String BODY_TEXT = "크레딧 개편과 프리미엄 출시를 안내드립니다";

    @Autowired
    JdbcTemplate jdbcTemplate;

    // AdminCreditControllerTest와 동일 — allowlist(app.admin.member-ids=admin-fixture) subject로 직접 발급
    private String adminToken() {
        return tokenService.issueAccessToken("admin-fixture");
    }

    private String uniqueTitle() {
        return "DEV619 공지 " + UUID.randomUUID();
    }

    private String uniqueSubject() {
        return "ann-" + UUID.randomUUID();
    }

    private void createAnnouncement(String audience, String title) throws Exception {
        mockMvc.perform(post("/api/admin/announcements")
                        .header("Authorization", "Bearer " + adminToken())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"audience\":\"" + audience + "\",\"title\":\"" + title
                                + "\",\"body\":\"" + BODY_TEXT + "\"}"))
                .andExpect(status().is2xxSuccessful());
    }

    private List<Map<String, Object>> myAnnouncements(String accessToken) throws Exception {
        String body = mockMvc.perform(get("/api/members/me/announcements")
                        .header("Authorization", "Bearer " + accessToken))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        return JsonPath.read(body, "$[*]");
    }

    private Optional<Map<String, Object>> findByTitle(String accessToken, String title) throws Exception {
        return myAnnouncements(accessToken).stream()
                .filter(a -> title.equals(a.get("title")))
                .findFirst();
    }

    private void acknowledge(String accessToken, Object... ids) throws Exception {
        String joined = Arrays.stream(ids).map(String::valueOf).collect(Collectors.joining(","));
        mockMvc.perform(post("/api/members/me/announcements/acknowledge")
                        .header("Authorization", "Bearer " + accessToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"ids\":[" + joined + "]}"))
                .andExpect(status().isOk());
    }

    /** 구독 활성/만료 상태를 직접 재현 — 쓰기 경로(RevenueCat 웹훅)는 이 테스트의 관심사가 아니다. */
    private void giveSubscription(String memberId, Instant expiresAt) {
        jdbcTemplate.update(
                "INSERT INTO member_subscription (member_id, entitlement, store, environment, expires_at, updated_at) "
                        + "VALUES (?, 'premium', 'APP_STORE', 'PRODUCTION', ?, ?)",
                memberId, Timestamp.from(expiresAt), Timestamp.from(Instant.now()));
    }

    // --- 계약: 등록·조회 ---

    @Test
    void 관리자가_등록한_ALL_공지는_구독_없는_회원_목록에도_보인다() throws Exception {
        String member = login(uniqueSubject()); // 공지 등록 전에 가입한 비구독 회원
        String title = uniqueTitle();
        createAnnouncement("ALL", title);

        Map<String, Object> found = findByTitle(member, title).orElseThrow(
                () -> new AssertionError("ALL 공지가 회원 목록에 보이지 않는다: " + title));
        assertThat(found.get("id")).isNotNull();
        assertThat(found.get("body")).isEqualTo(BODY_TEXT);
        assertThat(found.get("createdAt")).isNotNull();
    }

    // --- 불변식 4: 비관리자 403 + 부수효과 없음 ---

    @Test
    void 비관리자의_공지_등록은_403이고_어떤_공지도_생기지_않는다() throws Exception {
        String outsider = login(uniqueSubject());
        String title = uniqueTitle();

        mockMvc.perform(post("/api/admin/announcements")
                        .header("Authorization", "Bearer " + outsider)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"audience\":\"ALL\",\"title\":\"" + title
                                + "\",\"body\":\"" + BODY_TEXT + "\"}"))
                .andExpect(status().isForbidden());

        Long rows = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM announcement WHERE title = ?", Long.class, title);
        assertThat(rows).isZero();
        assertThat(findByTitle(outsider, title)).isEmpty();
    }

    // --- 계약: acknowledge ---

    @Test
    void 확인한_공지는_이후_목록에서_제외된다() throws Exception {
        String member = login(uniqueSubject());
        String title = uniqueTitle();
        createAnnouncement("ALL", title);
        Object id = findByTitle(member, title).orElseThrow().get("id");

        acknowledge(member, id);

        assertThat(findByTitle(member, title)).isEmpty();
    }

    @Test
    void acknowledge는_멱등이다_이미_확인한_id를_다시_보내도_에러가_없다() throws Exception {
        String member = login(uniqueSubject());
        String title = uniqueTitle();
        createAnnouncement("ALL", title);
        Object id = findByTitle(member, title).orElseThrow().get("id");

        acknowledge(member, id);
        acknowledge(member, id); // 재호출 — 200, 에러 없음
        acknowledge(member, id, id); // 같은 id 중복 포함도 무시

        assertThat(findByTitle(member, title)).isEmpty();
    }

    @Test
    void 한_회원의_확인은_다른_회원의_목록에_영향을_주지_않는다() throws Exception {
        String memberA = login(uniqueSubject());
        String memberB = login(uniqueSubject());
        String title = uniqueTitle();
        createAnnouncement("ALL", title);
        Object id = findByTitle(memberA, title).orElseThrow().get("id");

        acknowledge(memberA, id);

        assertThat(findByTitle(memberA, title)).isEmpty();
        assertThat(findByTitle(memberB, title)).isPresent();
    }

    // --- 불변식 6: PREMIUM audience ---

    @Test
    void PREMIUM_공지는_구독_활성_회원에게만_보인다() throws Exception {
        String premium = login(uniqueSubject());
        String free = login(uniqueSubject());
        giveSubscription(subjectOf(premium), Instant.now().plus(Duration.ofDays(30)));
        String title = uniqueTitle();
        createAnnouncement("PREMIUM", title);

        assertThat(findByTitle(premium, title)).isPresent();
        assertThat(findByTitle(free, title)).isEmpty();
    }

    @Test
    void 만료된_구독_회원에게는_PREMIUM_공지가_보이지_않는다() throws Exception {
        String expired = login(uniqueSubject());
        giveSubscription(subjectOf(expired), Instant.now().minus(Duration.ofDays(1)));
        String title = uniqueTitle();
        createAnnouncement("PREMIUM", title);

        assertThat(findByTitle(expired, title)).isEmpty();
    }

    // --- 불변식 5: 크레딧 불변 ---

    @Test
    void 공지_조회와_확인은_크레딧_잔액과_원장을_변경하지_않는다() throws Exception {
        String member = login(uniqueSubject());
        String memberId = subjectOf(member);
        String title = uniqueTitle();
        createAnnouncement("ALL", title);

        Integer balanceBefore = jdbcTemplate.queryForObject(
                "SELECT balance FROM member_credit WHERE member_id = ?", Integer.class, memberId);
        Long ledgerBefore = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM credit_transaction WHERE member_id = ?", Long.class, memberId);

        Object id = findByTitle(member, title).orElseThrow().get("id");
        acknowledge(member, id);
        myAnnouncements(member); // 확인 후 재조회까지 포함

        Integer balanceAfter = jdbcTemplate.queryForObject(
                "SELECT balance FROM member_credit WHERE member_id = ?", Integer.class, memberId);
        Long ledgerAfter = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM credit_transaction WHERE member_id = ?", Long.class, memberId);
        assertThat(balanceAfter).isEqualTo(balanceBefore);
        assertThat(ledgerAfter).isEqualTo(ledgerBefore);
    }
}
