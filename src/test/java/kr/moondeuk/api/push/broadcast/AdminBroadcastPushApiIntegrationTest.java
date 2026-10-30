package kr.moondeuk.api.push.broadcast;

import com.jayway.jsonpath.JsonPath;
import kr.moondeuk.api.support.AbstractApiIntegrationTest;
import kr.moondeuk.api.support.RecordingPostHogAnalytics;
import kr.moondeuk.api.support.RecordingReminderSender;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 관리자 브로드캐스트 푸시 (DEV-619) — API 계약·불변식 기준 통합 테스트.
 *
 * <p>계약: POST /api/admin/push/broadcast {kind, title, body, deeplinkType, dryRun}
 * <ul>
 *   <li>dryRun=true → 발송 0건, {targetCount}(푸시 토큰 보유·수신거부 아닌 대상 수)</li>
 *   <li>dryRun=false → 실발송, {targetCount, sentCount, skippedCount}</li>
 *   <li>관리자 allowlist 인가 — 비관리자 403, 부수효과 없음</li>
 * </ul>
 *
 * <p>멱등은 reminder_log PK(member_id, kind) 재사용 — kind는 테스트마다 유니크하게 발급해
 * 공유 DB에서 테스트 간 간섭을 끊는다(reminder_log.kind varchar(20) 안쪽 길이 유지).
 * 발송 관찰은 {@link RecordingReminderSender}(테스트 컨텍스트의 유일한 ready 센더)로 한다.
 * 다른 테스트 클래스가 만든 토큰 보유 회원도 함께 발송 대상이 되므로,
 * 전역 수치는 상대값(증감·0 여부)만, 회원 단위는 memberId로 필터해 단언한다.
 */
class AdminBroadcastPushApiIntegrationTest extends AbstractApiIntegrationTest {

    private static final String TITLE = "크레딧 개편 안내";
    private static final String BODY = "프리미엄이 출시됐어요";
    private static final String DEEPLINK = "notice";

    @Autowired
    JdbcTemplate jdbcTemplate;

    @Autowired
    RecordingReminderSender recordingSender;

    @Autowired
    RecordingPostHogAnalytics recordingAnalytics;

    @BeforeEach
    void resetSender() {
        recordingSender.reset();
        recordingAnalytics.reset();
    }

    // --- 헬퍼 ---

    private String adminToken() {
        return tokenService.issueAccessToken("admin-fixture");
    }

    /** reminder_log.kind varchar(20) 안쪽의 유니크 kind. */
    private String uniqueKind() {
        return "D619_" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);
    }

    private String memberWithFcmToken() throws Exception {
        String token = login("bcast-" + UUID.randomUUID());
        mockMvc.perform(post("/api/push/tokens")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"platform\":\"ANDROID\",\"kind\":\"FCM\",\"token\":\"tok-"
                                + UUID.randomUUID() + "\"}"))
                .andExpect(status().isNoContent());
        return token;
    }

    private void optOut(String accessToken) throws Exception {
        mockMvc.perform(put("/api/push/reminder-setting")
                        .header("Authorization", "Bearer " + accessToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"enabled\":false}"))
                .andExpect(status().isNoContent());
    }

    private String broadcastBody(String kind, boolean dryRun) {
        return "{\"kind\":\"" + kind + "\",\"title\":\"" + TITLE + "\",\"body\":\"" + BODY
                + "\",\"deeplinkType\":\"" + DEEPLINK + "\",\"dryRun\":" + dryRun + "}";
    }

    /** 200을 기대하는 정상 호출 — 응답 body(JSON)를 돌려준다. */
    private String broadcast(String kind, boolean dryRun) throws Exception {
        return mockMvc.perform(post("/api/admin/push/broadcast")
                        .header("Authorization", "Bearer " + adminToken())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(broadcastBody(kind, dryRun)))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
    }

    /**
     * 발송 실패 주입 중의 호출 — 실패 처리 방식(회원별 격리 200 vs 전체 5xx)은 계약이 아니므로
     * 응답을 단언하지 않고 부수효과(DB·발송 기록)만 본다.
     */
    private void broadcastIgnoringOutcome(String kind) {
        try {
            mockMvc.perform(post("/api/admin/push/broadcast")
                    .header("Authorization", "Bearer " + adminToken())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(broadcastBody(kind, false)));
        } catch (Exception ignored) {
            // 발송 예외가 요청까지 전파돼도 무방 — 재호출 시 중복 없음만이 계약이다
        }
    }

    private int targetCountOf(String responseBody) {
        return JsonPath.read(responseBody, "$.targetCount");
    }

    private long logCount(String memberId, String kind) {
        Long count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM reminder_log WHERE member_id = ? AND kind = ?",
                Long.class, memberId, kind);
        return count == null ? 0 : count;
    }

    private long logCountForKind(String kind) {
        Long count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM reminder_log WHERE kind = ?", Long.class, kind);
        return count == null ? 0 : count;
    }

    // --- 불변식 7 + 계약: dryRun ---

    @Test
    void dryRun은_발송도_이력_기록도_없이_대상_수만_반환한다() throws Exception {
        memberWithFcmToken();
        String kind = uniqueKind();

        String response = broadcast(kind, true);

        assertThat(targetCountOf(response)).isGreaterThanOrEqualTo(1);
        assertThat(recordingSender.totalSends()).isZero();
        assertThat(logCountForKind(kind)).isZero();
    }

    @Test
    void 대상_수는_토큰_보유_회원_추가를_반영하고_수신거부_회원을_제외한다() throws Exception {
        String kind = uniqueKind();
        int baseline = targetCountOf(broadcast(kind, true));

        String member = memberWithFcmToken();
        assertThat(targetCountOf(broadcast(kind, true))).isEqualTo(baseline + 1);

        optOut(member);
        assertThat(targetCountOf(broadcast(kind, true))).isEqualTo(baseline);
    }

    // --- 계약: 실발송 응답·메시지 ---

    @Test
    void 실발송은_대상_회원에게_요청한_메시지를_1회_보내고_이력을_남긴다() throws Exception {
        String member = memberWithFcmToken();
        String memberId = subjectOf(member);
        String kind = uniqueKind();

        String response = broadcast(kind, false);

        assertThat(targetCountOf(response)).isGreaterThanOrEqualTo(1);
        assertThat((int) JsonPath.read(response, "$.sentCount")).isGreaterThanOrEqualTo(1);
        assertThat((Object) JsonPath.read(response, "$.skippedCount")).isInstanceOf(Number.class);

        assertThat(recordingSender.sendCountTo(memberId)).isEqualTo(1);
        var message = recordingSender.lastMessageTo(memberId);
        assertThat(message.title()).isEqualTo(TITLE);
        assertThat(message.body()).isEqualTo(BODY);
        assertThat(message.deeplinkType()).isEqualTo(DEEPLINK);
        assertThat(logCount(memberId, kind)).isEqualTo(1);
    }

    // --- 불변식 1: 멱등 ---

    @Test
    void 같은_kind를_두_번_호출해도_이미_발송된_회원에게_재발송하지_않는다() throws Exception {
        String member = memberWithFcmToken();
        String memberId = subjectOf(member);
        String kind = uniqueKind();

        broadcast(kind, false);
        String second = broadcast(kind, false);

        assertThat(recordingSender.sendCountTo(memberId)).isEqualTo(1);
        assertThat((int) JsonPath.read(second, "$.sentCount")).isZero();
        assertThat(logCount(memberId, kind)).isEqualTo(1);
    }

    // --- 불변식 2: 수신거부 ---

    @Test
    void 수신거부_회원에게는_발송하지_않는다() throws Exception {
        String optedOut = memberWithFcmToken();
        optOut(optedOut);
        String receiver = memberWithFcmToken();
        String kind = uniqueKind();

        broadcast(kind, false);

        assertThat(recordingSender.sendCountTo(subjectOf(optedOut))).isZero();
        assertThat(recordingSender.sendCountTo(subjectOf(receiver))).isEqualTo(1);
    }

    // --- 불변식 3: markSent 선행 (유실 허용, 중복 금지) ---

    @Test
    void 발송_이력은_실제_발송보다_먼저_남는다_발송이_실패한_회원도_이력이_있다() throws Exception {
        String member = memberWithFcmToken();
        String memberId = subjectOf(member);
        recordingSender.failFor(memberId);
        String kind = uniqueKind();

        broadcastIgnoringOutcome(kind);

        assertThat(recordingSender.sendCountTo(memberId)).isZero(); // 발송은 실패(유실 허용)
        assertThat(logCount(memberId, kind)).isEqualTo(1);          // 이력은 발송보다 먼저 남았다
    }

    @Test
    void 발송_도중_실패_후_재호출해도_어떤_회원에게도_중복_발송이_없다() throws Exception {
        String ok = memberWithFcmToken();
        String okId = subjectOf(ok);
        String boom = memberWithFcmToken();
        String boomId = subjectOf(boom);
        String kind = uniqueKind();

        recordingSender.failFor(boomId);
        broadcastIgnoringOutcome(kind);
        recordingSender.failFor(null);
        broadcast(kind, false); // 재호출은 정상 완료되어야 한다

        assertThat(recordingSender.sendCountTo(okId)).isEqualTo(1);   // 두 호출 합산 1회뿐
        assertThat(recordingSender.sendCountTo(boomId)).isZero();     // 이력이 먼저라 재발송 없음
        assertThat(logCount(okId, kind)).isEqualTo(1);
        assertThat(logCount(boomId, kind)).isEqualTo(1);
    }

    // --- 계측: reminder_sent (발송 수 분모 — DEV-619 완료 조건) ---

    @Test
    void 실발송은_발송_회원마다_reminder_sent_계측_이벤트를_남긴다() throws Exception {
        String receiver = memberWithFcmToken();
        String receiverId = subjectOf(receiver);
        String optedOut = memberWithFcmToken();
        String optedOutId = subjectOf(optedOut);
        optOut(optedOut);
        String kind = uniqueKind();

        broadcast(kind, true); // dryRun — 계측 없음
        assertThat(recordingAnalytics.reminderSentCount(receiverId, kind)).isZero();

        broadcast(kind, false); // 실발송 — 발송 회원마다 1건, 요청 값 그대로
        assertThat(recordingAnalytics.reminderSentCount(receiverId, kind)).isEqualTo(1);
        assertThat(recordingAnalytics.lastReminderSent(receiverId, kind).deeplinkType())
                .isEqualTo(DEEPLINK);
        assertThat(recordingAnalytics.reminderSentCount(optedOutId, kind)).isZero(); // 수신거부 — 계측 없음

        broadcast(kind, false); // 이미 발송된 회원 — 추가 계측 없음
        assertThat(recordingAnalytics.reminderSentCount(receiverId, kind)).isEqualTo(1);
    }

    // --- 불변식 4: 비관리자 403 + 부수효과 없음 ---

    @Test
    void 비관리자의_브로드캐스트는_403이고_발송도_이력도_없다() throws Exception {
        memberWithFcmToken();
        String outsider = login("bcast-" + UUID.randomUUID());
        String kind = uniqueKind();

        mockMvc.perform(post("/api/admin/push/broadcast")
                        .header("Authorization", "Bearer " + outsider)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(broadcastBody(kind, false)))
                .andExpect(status().isForbidden());

        assertThat(recordingSender.totalSends()).isZero();
        assertThat(logCountForKind(kind)).isZero();
    }
}
