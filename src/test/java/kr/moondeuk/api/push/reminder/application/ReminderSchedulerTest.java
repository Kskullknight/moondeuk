package kr.moondeuk.api.push.reminder.application;

import kr.moondeuk.api.push.domain.PushPlatform;
import kr.moondeuk.api.push.domain.PushToken;
import kr.moondeuk.api.push.domain.PushTokenKind;
import kr.moondeuk.api.push.reminder.domain.ReminderMessage;
import kr.moondeuk.api.push.reminder.repository.ReminderSegmentReader;
import kr.moondeuk.api.push.reminder.repository.ReminderStore;
import kr.moondeuk.api.push.repository.PushTokenStore;
import kr.moondeuk.api.shared.analytics.PostHogAnalytics;
import kr.moondeuk.api.shared.analytics.PostHogProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

class ReminderSchedulerTest {

    // 2026-10-02 19:00 KST
    static final Instant NOW = Instant.parse("2026-10-02T10:00:00Z");
    static final ZoneId KST = ZoneId.of("Asia/Seoul");

    FakeSegmentReader segmentReader;
    FakeReminderStore reminderStore;
    FakeTokenStore tokenStore;
    RecordingReminderSender sender;

    @BeforeEach
    void setUp() {
        segmentReader = new FakeSegmentReader();
        reminderStore = new FakeReminderStore();
        tokenStore = new FakeTokenStore();
        sender = new RecordingReminderSender();
    }

    ReminderScheduler scheduler() {
        return scheduler(1, List.of(3, 7));
    }

    ReminderScheduler scheduler(int signupAfterDays, List<Integer> lapsedDays) {
        PostHogAnalytics noopAnalytics = new PostHogAnalytics(
                Optional.empty(), new PostHogProperties(null, null, "test"));
        return new ReminderScheduler(segmentReader, reminderStore, tokenStore, List.of(sender),
                noopAnalytics, signupAfterDays, lapsedDays, Clock.fixed(NOW, KST));
    }

    @Test
    void 가입_미생성_멤버에게_생성_리마인더를_보내고_이력을_남긴다() {
        segmentReader.signupTargets = List.of("m1");
        tokenStore.tokens.put("m1", List.of(fcmToken("m1")));

        scheduler().dispatchReminders();

        assertThat(sender.sent).hasSize(1);
        assertThat(sender.sent.getFirst().message().deeplinkType()).isEqualTo("reminder_create");
        assertThat(reminderStore.sentLog).containsKey("m1:SIGNUP_NO_QUIZ");
    }

    @Test
    void 가입_세그먼트_조회_구간은_설정_일수_전_KST_하루다() {
        scheduler().dispatchReminders();

        assertThat(segmentReader.signupWindow[0]).isEqualTo(Instant.parse("2026-09-30T15:00:00Z"));
        assertThat(segmentReader.signupWindow[1]).isEqualTo(Instant.parse("2026-10-01T15:00:00Z"));
    }

    @Test
    void 가입_일차_설정을_바꾸면_조회_구간이_따라온다() {
        scheduler(3, List.of()).dispatchReminders();

        assertThat(segmentReader.signupWindow[0]).isEqualTo(Instant.parse("2026-09-28T15:00:00Z"));
        assertThat(segmentReader.signupWindow[1]).isEqualTo(Instant.parse("2026-09-29T15:00:00Z"));
    }

    @Test
    void 복습_이탈_일차마다_각각_보낸다() {
        segmentReader.lapsedByWindow.put("2026-09-28T15:00:00Z",
                List.of(new ReminderSegmentReader.LapsedReviewer("m3", 12, Instant.parse("2026-09-29T05:00:00Z"))));
        segmentReader.lapsedByWindow.put("2026-09-24T15:00:00Z",
                List.of(new ReminderSegmentReader.LapsedReviewer("m7", 4, Instant.parse("2026-09-25T05:00:00Z"))));
        tokenStore.tokens.put("m3", List.of(fcmToken("m3")));
        tokenStore.tokens.put("m7", List.of(fcmToken("m7")));

        scheduler().dispatchReminders();

        assertThat(sender.sent).hasSize(2);
        assertThat(sender.sent.getFirst().message().deeplinkType()).isEqualTo("reminder_review");
        assertThat(reminderStore.sentLog).containsKeys("m3:REVIEW_LAPSED_3D", "m7:REVIEW_LAPSED_7D");
    }

    @Test
    void 이탈_일차_설정을_바꾸면_kind_와_조회_구간이_따라온다() {
        segmentReader.lapsedByWindow.put("2026-09-17T15:00:00Z",
                List.of(new ReminderSegmentReader.LapsedReviewer("m14", 2, Instant.parse("2026-09-18T05:00:00Z"))));
        tokenStore.tokens.put("m14", List.of(fcmToken("m14")));

        scheduler(1, List.of(14)).dispatchReminders();

        assertThat(reminderStore.sentLog).containsKey("m14:REVIEW_LAPSED_14D");
    }

    @Test
    void due가_없으면_복습_리마인더를_보내지_않는다() {
        segmentReader.lapsedByWindow.put("2026-09-28T15:00:00Z",
                List.of(new ReminderSegmentReader.LapsedReviewer("m3", 0, Instant.parse("2026-09-29T05:00:00Z"))));
        tokenStore.tokens.put("m3", List.of(fcmToken("m3")));

        scheduler().dispatchReminders();

        assertThat(sender.sent).isEmpty();
        assertThat(reminderStore.sentLog).isEmpty();
    }

    @Test
    void 마지막_복습_이후_이미_보냈으면_건너뛴다() {
        Instant lastReviewed = Instant.parse("2026-09-29T05:00:00Z");
        segmentReader.lapsedByWindow.put("2026-09-28T15:00:00Z",
                List.of(new ReminderSegmentReader.LapsedReviewer("m3", 5, lastReviewed)));
        tokenStore.tokens.put("m3", List.of(fcmToken("m3")));
        reminderStore.lastSent.put("m3:REVIEW_LAPSED_3D", lastReviewed.plusSeconds(3600));

        scheduler().dispatchReminders();

        assertThat(sender.sent).isEmpty();
    }

    @Test
    void 재이탈이면_과거_발송_이력이_있어도_다시_보낸다() {
        Instant lastReviewed = Instant.parse("2026-09-29T05:00:00Z");
        segmentReader.lapsedByWindow.put("2026-09-28T15:00:00Z",
                List.of(new ReminderSegmentReader.LapsedReviewer("m3", 5, lastReviewed)));
        tokenStore.tokens.put("m3", List.of(fcmToken("m3")));
        reminderStore.lastSent.put("m3:REVIEW_LAPSED_3D", lastReviewed.minusSeconds(86400 * 10));

        scheduler().dispatchReminders();

        assertThat(sender.sent).hasSize(1);
    }

    @Test
    void 무효_토큰은_발송_판정에_따라_정리한다() {
        segmentReader.signupTargets = List.of("m1");
        tokenStore.tokens.put("m1", List.of(fcmToken("m1")));
        sender.valid = false;

        scheduler().dispatchReminders();

        assertThat(tokenStore.deleted).containsExactly("m1");
    }

    @Test
    void 준비된_센더가_없으면_조회조차_하지_않는다() {
        segmentReader.signupTargets = List.of("m1");
        sender.ready = false;

        scheduler().dispatchReminders();

        assertThat(segmentReader.signupWindow[0]).isNull();
        assertThat(sender.sent).isEmpty();
    }

    @Test
    void 한_멤버_발송_실패가_배치를_멈추지_않는다() {
        segmentReader.signupTargets = List.of("boom", "m2");
        tokenStore.tokens.put("boom", List.of(fcmToken("boom")));
        tokenStore.tokens.put("m2", List.of(fcmToken("m2")));
        sender.failFor = "boom";

        scheduler().dispatchReminders();

        assertThat(sender.sent).extracting(s -> s.token().memberId()).containsExactly("m2");
    }

    static PushToken fcmToken(String memberId) {
        return new PushToken("tok-" + memberId, memberId, PushPlatform.ANDROID, PushTokenKind.FCM);
    }

    static class FakeSegmentReader implements ReminderSegmentReader {
        List<String> signupTargets = List.of();
        Map<String, List<LapsedReviewer>> lapsedByWindow = new HashMap<>();
        Instant[] signupWindow = new Instant[2];

        @Override
        public List<String> findSignupTargets(Instant dayStart, Instant dayEnd) {
            signupWindow[0] = dayStart;
            signupWindow[1] = dayEnd;
            return signupTargets;
        }

        @Override
        public List<LapsedReviewer> findLapsedReviewers(Instant dayStart, Instant dayEnd, Instant now) {
            return lapsedByWindow.getOrDefault(dayStart.toString(), List.of());
        }

        @Override
        public List<String> findBroadcastTargets() {
            return List.of(); // 브로드캐스트(DEV-619)는 이 테스트의 관심사가 아니다
        }
    }

    static class FakeReminderStore implements ReminderStore {
        Map<String, Instant> lastSent = new HashMap<>();
        Map<String, Instant> sentLog = new HashMap<>();

        @Override
        public Optional<Instant> lastSentAt(String memberId, String kind) {
            return Optional.ofNullable(lastSent.get(memberId + ":" + kind));
        }

        @Override
        public void markSent(String memberId, String kind, Instant sentAt) {
            sentLog.put(memberId + ":" + kind, sentAt);
        }

        @Override
        public boolean reminderEnabled(String memberId) {
            return true;
        }

        @Override
        public void setReminderEnabled(String memberId, boolean enabled) {
        }

        @Override
        public void deleteAllByMemberId(String memberId) {
        }
    }

    static class FakeTokenStore implements PushTokenStore {
        Map<String, List<PushToken>> tokens = new HashMap<>();
        List<String> deleted = new ArrayList<>();

        @Override
        public void upsert(PushToken token) {
        }

        @Override
        public void deleteOwned(String memberId, String token) {
            deleted.add(memberId);
        }

        @Override
        public void deleteAllByMemberId(String memberId) {
        }

        @Override
        public List<PushToken> findAllByMemberId(String memberId) {
            return tokens.getOrDefault(memberId, List.of());
        }
    }

    record Sent(PushToken token, ReminderMessage message) {
    }

    static class RecordingReminderSender implements ReminderSender {
        List<Sent> sent = new ArrayList<>();
        boolean ready = true;
        boolean valid = true;
        String failFor;

        @Override
        public boolean supports(PushTokenKind kind) {
            return kind == PushTokenKind.FCM || kind == PushTokenKind.APNS_ALERT;
        }

        @Override
        public boolean ready() {
            return ready;
        }

        @Override
        public boolean send(PushToken token, ReminderMessage message) {
            if (token.memberId().equals(failFor)) {
                throw new IllegalStateException("발송 실패");
            }
            sent.add(new Sent(token, message));
            return valid;
        }
    }
}
