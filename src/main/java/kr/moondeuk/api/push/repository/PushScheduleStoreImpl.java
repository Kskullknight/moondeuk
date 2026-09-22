package kr.moondeuk.api.push.repository;

import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;

@Repository
public class PushScheduleStoreImpl implements PushScheduleStore {

    private final PushScheduleJpaRepository jpa;

    public PushScheduleStoreImpl(PushScheduleJpaRepository jpa) {
        this.jpa = jpa;
    }

    @Override
    @Transactional
    public void upsert(String memberId, Instant nextDueAt) {
        jpa.save(new PushScheduleJpaEntity(memberId, nextDueAt, Instant.now()));
    }

    @Override
    @Transactional
    public void delete(String memberId) {
        jpa.deleteById(memberId);
    }

    @Override
    public List<String> findDueMemberIds(Instant now) {
        return jpa.findAllByNextDueAtLessThanEqual(now).stream().map(e -> e.memberId).toList();
    }
}
