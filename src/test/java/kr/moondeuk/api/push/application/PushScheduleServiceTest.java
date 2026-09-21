package kr.moondeuk.api.push.application;

import kr.moondeuk.api.push.repository.PushScheduleStore;
import kr.moondeuk.api.review.reviewcard.repository.MemberDueReader;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

class PushScheduleServiceTest {

    static final Instant FUTURE_DUE = Instant.parse("2026-09-22T09:00:00Z");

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

    static MemberDueReader reader(Instant nextDue, boolean hasDue) {
        return new MemberDueReader() {
            @Override
            public Optional<Instant> nextDueAfter(String memberId, Instant now) {
                return Optional.ofNullable(nextDue);
            }

            @Override
            public boolean hasDueAt(String memberId, Instant now) {
                return hasDue;
            }
        };
    }

    @Test
    void 미래_due가_있으면_그_시각으로_예약() {
        FakeScheduleStore store = new FakeScheduleStore();
        new PushScheduleService(reader(FUTURE_DUE, false), store).reschedule("m1");

        assertThat(store.schedules).containsEntry("m1", FUTURE_DUE);
    }

    @Test
    void 미래_due가_없으면_예약_삭제() {
        FakeScheduleStore store = new FakeScheduleStore();
        store.upsert("m1", FUTURE_DUE);

        new PushScheduleService(reader(null, false), store).reschedule("m1");

        assertThat(store.schedules).doesNotContainKey("m1");
    }

    @Test
    void 즉시_예약은_지금_시각으로_잡힌다() {
        FakeScheduleStore store = new FakeScheduleStore();
        new PushScheduleService(reader(null, true), store).scheduleImmediate("m1");

        assertThat(store.schedules).containsKey("m1");
        assertThat(store.findDueMemberIds(Instant.now().plusSeconds(1))).contains("m1");
    }

    @Test
    void 조회_실패는_삼킨다_채점_흐름을_깨지_않는다() {
        FakeScheduleStore store = new FakeScheduleStore();
        MemberDueReader failing = new MemberDueReader() {
            @Override
            public Optional<Instant> nextDueAfter(String memberId, Instant now) {
                throw new IllegalStateException("db down");
            }

            @Override
            public boolean hasDueAt(String memberId, Instant now) {
                throw new IllegalStateException("db down");
            }
        };

        new PushScheduleService(failing, store).reschedule("m1"); // 예외 전파 없어야 함

        assertThat(store.schedules).isEmpty();
    }
}
