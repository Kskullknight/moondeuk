package kr.moondeuk.api.push.reminder.repository;

import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;

@Repository
public class ReminderSlotClaimImpl implements ReminderSlotClaim {

    private final ReminderLogJpaRepository logJpa;

    public ReminderSlotClaimImpl(ReminderLogJpaRepository logJpa) {
        this.logJpa = logJpa;
    }

    // ON DUPLICATE KEY UPDATE 는 쓰지 않는다 — prod JDBC 에 useAffectedRows 가 없어 값이 안 바뀌어도 1 을 돌려줄 수 있다.
    @Override
    @Transactional
    public boolean claim(String memberId, String kind, Instant slotStart, Instant now) {
        return logJpa.insertIgnore(memberId, kind, now) == 1
                || logJpa.advance(memberId, kind, slotStart, now) == 1;
    }
}
