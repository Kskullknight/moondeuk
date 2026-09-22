package kr.moondeuk.api.push.application;

import kr.moondeuk.api.push.domain.PushPlatform;
import kr.moondeuk.api.push.domain.PushToken;
import kr.moondeuk.api.push.domain.PushTokenKind;
import kr.moondeuk.api.push.repository.PushScheduleStore;
import kr.moondeuk.api.push.repository.PushTokenStore;
import kr.moondeuk.api.review.reviewcard.repository.MemberDueReader;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

class PushDispatchSchedulerTest {

    static final Instant PAST = Instant.parse("2026-09-21T00:00:00Z");

    FakeScheduleStore scheduleStore;
    FakeTokenStore tokenStore;
    RecordingSender sender;
    List<String> rescheduled;
    boolean hasDue;

    @BeforeEach
    void setUp() {
        scheduleStore = new FakeScheduleStore();
        tokenStore = new FakeTokenStore();
        sender = new RecordingSender();
        rescheduled = new ArrayList<>();
        hasDue = true;
    }

    PushDispatchScheduler scheduler() {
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
        return new PushDispatchScheduler(scheduleStore, tokenStore, dueReader, rescheduler, List.of(sender));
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

    static class RecordingSender implements PushSender {
        final List<String> sent = new ArrayList<>();
        final List<String> invalidTokens = new ArrayList<>();
        final List<String> throwFor = new ArrayList<>();
        boolean readyFlag = true;

        @Override
        public boolean supports(PushTokenKind kind) {
            return kind == PushTokenKind.FCM;
        }

        @Override
        public boolean ready() {
            return readyFlag;
        }

        @Override
        public boolean send(PushToken token) {
            if (throwFor.contains(token.token())) {
                throw new IllegalStateException("boom");
            }
            sent.add(token.token());
            return !invalidTokens.contains(token.token());
        }
    }
}
