package kr.moondeuk.api.push.application;

import com.posthog.java.PostHog;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import kr.moondeuk.api.push.domain.PushPlatform;
import kr.moondeuk.api.push.domain.PushToken;
import kr.moondeuk.api.push.domain.PushTokenKind;
import kr.moondeuk.api.push.repository.PushScheduleStore;
import kr.moondeuk.api.push.repository.PushTokenStore;
import kr.moondeuk.api.review.reviewcard.repository.MemberDueReader;
import kr.moondeuk.api.shared.analytics.PostHogAnalytics;
import kr.moondeuk.api.shared.analytics.PostHogProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;

class PushDispatchSchedulerTest {

    static final Instant PAST = Instant.parse("2026-09-21T00:00:00Z");
    static final PostHogProperties PROPS = new PostHogProperties(null, "https://us.i.posthog.com", "test");

    FakeScheduleStore scheduleStore;
    FakeTokenStore tokenStore;
    RecordingSender sender;
    RecordingSender apnsSender;
    MeterRegistry meters;
    RecordingAnalytics analytics;
    List<String> rescheduled;
    boolean hasDue;

    @BeforeEach
    void setUp() {
        scheduleStore = new FakeScheduleStore();
        tokenStore = new FakeTokenStore();
        sender = new RecordingSender(PushTokenKind.FCM);
        apnsSender = new RecordingSender(PushTokenKind.LA_START);
        meters = new SimpleMeterRegistry();
        analytics = new RecordingAnalytics();
        rescheduled = new ArrayList<>();
        hasDue = true;
    }

    PushDispatchScheduler scheduler() {
        return scheduler(analytics);
    }

    PushDispatchScheduler scheduler(PostHogAnalytics postHogAnalytics) {
        MemberDueReader dueReader = new MemberDueReader() {
            @Override
            public Optional<Instant> nextDueAfter(String memberId, Instant now) {
                return Optional.empty();
            }

            @Override
            public boolean hasDueAt(String memberId, Instant now) {
                return hasDue;
            }
        };
        PushRescheduler rescheduler = new PushRescheduler() {
            @Override
            public void reschedule(String memberId) {
                rescheduled.add(memberId);
                scheduleStore.delete(memberId);
            }

            @Override
            public void scheduleImmediate(String memberId) {
            }
        };
        return new PushDispatchScheduler(scheduleStore, tokenStore, dueReader, rescheduler,
                List.of(sender, apnsSender), meters, postHogAnalytics);
    }

    @Test
    void due_예약이_있으면_모든_토큰에_발송하고_재예약한다() {
        scheduleStore.upsert("m1", PAST);
        tokenStore.tokens.put("t1", new PushToken("t1", "m1", PushPlatform.ANDROID, PushTokenKind.FCM));
        tokenStore.tokens.put("t2", new PushToken("t2", "m1", PushPlatform.ANDROID, PushTokenKind.FCM));

        scheduler().dispatchDue();

        assertThat(sender.sent).containsExactlyInAnyOrder("t1", "t2");
        assertThat(rescheduled).containsExactly("m1");
    }

    @Test
    void 발사_직전_due가_사라졌으면_쏘지_않고_재예약만_한다() {
        hasDue = false;
        scheduleStore.upsert("m1", PAST);
        tokenStore.tokens.put("t1", new PushToken("t1", "m1", PushPlatform.ANDROID, PushTokenKind.FCM));

        scheduler().dispatchDue();

        assertThat(sender.sent).isEmpty();
        assertThat(rescheduled).containsExactly("m1");
    }

    @Test
    void 무효_토큰은_발송_판정에_따라_정리된다() {
        scheduleStore.upsert("m1", PAST);
        tokenStore.tokens.put("dead", new PushToken("dead", "m1", PushPlatform.ANDROID, PushTokenKind.FCM));
        sender.invalidTokens.add("dead");

        scheduler().dispatchDue();

        assertThat(tokenStore.tokens).doesNotContainKey("dead");
    }

    @Test
    void 미설정_발송자는_건너뛴다() {
        scheduleStore.upsert("m1", PAST);
        tokenStore.tokens.put("t1", new PushToken("t1", "m1", PushPlatform.ANDROID, PushTokenKind.FCM));
        sender.readyFlag = false;

        scheduler().dispatchDue();

        assertThat(sender.sent).isEmpty();
        assertThat(rescheduled).containsExactly("m1"); // 예약은 굴러간다
    }

    @Test
    void kind가_다른_토큰은_해당_발송자를_타지_않는다() {
        scheduleStore.upsert("m1", PAST);
        tokenStore.tokens.put("ios", new PushToken("ios", "m1", PushPlatform.IOS, PushTokenKind.LA_START));

        scheduler().dispatchDue(); // sender 는 FCM 전용

        assertThat(sender.sent).isEmpty();
    }

    double count(String kind, String result) {
        Counter counter = meters.find("push.dispatch").tags("kind", kind, "result", result).counter();
        return counter == null ? 0 : counter.count();
    }

    double totalCount() {
        return meters.find("push.dispatch").counters().stream().mapToDouble(Counter::count).sum();
    }

    void fcmToken(String token, String memberId) {
        tokenStore.tokens.put(token, new PushToken(token, memberId, PushPlatform.ANDROID, PushTokenKind.FCM));
    }

    void apnsToken(String token, String memberId) {
        tokenStore.tokens.put(token, new PushToken(token, memberId, PushPlatform.IOS, PushTokenKind.LA_START));
    }

    @Test
    void APNs_발송_성공이면_sent_카운터가_kind별로_증가한다() {
        scheduleStore.upsert("m1", PAST);
        apnsToken("t1", "m1");

        scheduler().dispatchDue();

        assertThat(count("LA_START", "sent")).isEqualTo(1);
        assertThat(count("FCM", "sent")).isZero();
    }

    @Test
    void FCM_발송_성공이면_sent_카운터가_kind별로_증가한다() {
        scheduleStore.upsert("m1", PAST);
        fcmToken("t1", "m1");

        scheduler().dispatchDue();

        assertThat(count("FCM", "sent")).isEqualTo(1);
        assertThat(count("LA_START", "sent")).isZero();
    }

    @Test
    void 발송_성공이면_lockscreen_push_sent_이벤트를_토큰_kind와_함께_남긴다() {
        scheduleStore.upsert("m1", PAST);
        apnsToken("t1", "m1");

        scheduler().dispatchDue();

        assertThat(analytics.pushSent).containsExactly("m1:LA_START");
    }

    @Test
    void due가_사라져_발송을_건너뛰면_skipped만_세고_이벤트는_남기지_않는다() {
        scheduleStore.upsert("m1", PAST);
        apnsToken("t1", "m1");
        apnsSender.skipFor.add("t1");

        scheduler().dispatchDue();

        assertThat(count("LA_START", "skipped")).isEqualTo(1);
        assertThat(count("LA_START", "sent")).isZero();
        assertThat(analytics.pushSent).isEmpty();
        assertThat(tokenStore.tokens).containsKey("t1");
    }

    @Test
    void 무효_토큰이면_invalid_token을_세고_토큰을_정리한다() {
        scheduleStore.upsert("m1", PAST);
        apnsToken("dead", "m1");
        apnsSender.invalidTokens.add("dead");

        scheduler().dispatchDue();

        assertThat(count("LA_START", "invalid_token")).isEqualTo(1);
        assertThat(analytics.pushSent).isEmpty();
        assertThat(tokenStore.tokens).doesNotContainKey("dead");
    }

    @Test
    void 발송_예외면_failed를_세고_재예약하며_다음_유저는_계속_처리한다() {
        scheduleStore.upsert("boom", PAST);
        scheduleStore.upsert("ok", PAST);
        apnsToken("tb", "boom");
        apnsToken("to", "ok");
        apnsSender.throwFor.add("tb");

        scheduler().dispatchDue();

        assertThat(count("LA_START", "failed")).isEqualTo(1);
        assertThat(count("LA_START", "sent")).isEqualTo(1);
        assertThat(analytics.pushSent).containsExactly("ok:LA_START");
        assertThat(rescheduled).containsExactlyInAnyOrder("boom", "ok");
    }

    @Test
    void 토큰이_여러_개면_토큰별로_따로_센다() {
        scheduleStore.upsert("m1", PAST);
        apnsToken("t1", "m1");
        apnsToken("t2", "m1");

        scheduler().dispatchDue();

        assertThat(count("LA_START", "sent")).isEqualTo(2);
        assertThat(analytics.pushSent).hasSize(2);
    }

    @Test
    void 예약은_있는데_due가_없으면_발송_시도_없이_no_due만_세고_재예약한다() {
        hasDue = false;
        scheduleStore.upsert("m1", PAST);
        apnsToken("t1", "m1");

        scheduler().dispatchDue();

        assertThat(count("none", "no_due")).isEqualTo(1);
        assertThat(totalCount()).isEqualTo(1);
        assertThat(apnsSender.sent).isEmpty();
        assertThat(rescheduled).containsExactly("m1");
    }

    @Test
    void sender가_ready가_아니면_아무것도_세지_않는다() {
        scheduleStore.upsert("m1", PAST);
        apnsToken("t1", "m1");
        apnsSender.readyFlag = false;

        scheduler().dispatchDue();

        assertThat(totalCount()).isZero();
        assertThat(analytics.pushSent).isEmpty();
    }

    @Test
    void PostHog_캡처가_실패해도_토큰_처리와_재예약은_그대로_진행된다() {
        PostHog postHog = mock(PostHog.class);
        doThrow(new IllegalStateException("posthog down")).when(postHog).capture(anyString(), anyString(), any());
        PostHogAnalytics failing = new PostHogAnalytics(Optional.of(postHog), PROPS);
        scheduleStore.upsert("m1", PAST);
        apnsToken("t1", "m1");
        apnsToken("dead", "m1");
        apnsSender.invalidTokens.add("dead");

        scheduler(failing).dispatchDue();

        assertThat(count("LA_START", "sent")).isEqualTo(1);
        assertThat(count("LA_START", "failed")).isZero();
        assertThat(tokenStore.tokens).doesNotContainKey("dead");
        assertThat(rescheduled).containsExactly("m1");
    }

    @Test
    void 발송_예외는_유저_단위로_격리되고_예약은_전진한다() {
        scheduleStore.upsert("boom", PAST);
        scheduleStore.upsert("ok", PAST);
        tokenStore.tokens.put("tb", new PushToken("tb", "boom", PushPlatform.ANDROID, PushTokenKind.FCM));
        tokenStore.tokens.put("to", new PushToken("to", "ok", PushPlatform.ANDROID, PushTokenKind.FCM));
        sender.throwFor.add("tb");

        scheduler().dispatchDue();

        assertThat(sender.sent).contains("to");
        assertThat(rescheduled).containsExactlyInAnyOrder("boom", "ok"); // 실패자도 예약 전진(매분 재실패 방지)
    }

    static class FakeScheduleStore implements PushScheduleStore {
        final Map<String, Instant> schedules = new HashMap<>();

        @Override
        public void upsert(String memberId, Instant nextDueAt) {
            schedules.put(memberId, nextDueAt);
        }

        @Override
        public void delete(String memberId) {
            schedules.remove(memberId);
        }

        @Override
        public List<String> findDueMemberIds(Instant now) {
            return schedules.entrySet().stream()
                    .filter(e -> !e.getValue().isAfter(now))
                    .map(Map.Entry::getKey).toList();
        }
    }

    static class FakeTokenStore implements PushTokenStore {
        final Map<String, PushToken> tokens = new HashMap<>();

        @Override
        public void upsert(PushToken token) {
            tokens.put(token.token(), token);
        }

        @Override
        public void deleteOwned(String memberId, String token) {
            PushToken existing = tokens.get(token);
            if (existing != null && existing.memberId().equals(memberId)) {
                tokens.remove(token);
            }
        }

        @Override
        public void deleteAllByMemberId(String memberId) {
            tokens.values().removeIf(t -> t.memberId().equals(memberId));
        }

        @Override
        public List<PushToken> findAllByMemberId(String memberId) {
            return tokens.values().stream().filter(t -> t.memberId().equals(memberId)).toList();
        }
    }

    static class RecordingAnalytics extends PostHogAnalytics {
        final List<String> pushSent = new ArrayList<>();

        RecordingAnalytics() {
            super(Optional.empty(), PROPS);
        }

        @Override
        public void lockscreenPushSent(String memberId, String tokenKind) {
            pushSent.add(memberId + ":" + tokenKind);
        }
    }

    static class RecordingSender implements PushSender {
        final PushTokenKind kind;
        final List<String> sent = new ArrayList<>();
        final List<String> invalidTokens = new ArrayList<>();
        final List<String> skipFor = new ArrayList<>();
        final List<String> throwFor = new ArrayList<>();
        boolean readyFlag = true;

        RecordingSender(PushTokenKind kind) {
            this.kind = kind;
        }

        @Override
        public boolean supports(PushTokenKind tokenKind) {
            return tokenKind == kind;
        }

        @Override
        public boolean ready() {
            return readyFlag;
        }

        @Override
        public PushSendResult send(PushToken token) {
            if (throwFor.contains(token.token())) {
                throw new IllegalStateException("boom");
            }
            if (skipFor.contains(token.token())) {
                return PushSendResult.SKIPPED;
            }
            sent.add(token.token());
            return invalidTokens.contains(token.token()) ? PushSendResult.INVALID_TOKEN : PushSendResult.SENT;
        }
    }
}
