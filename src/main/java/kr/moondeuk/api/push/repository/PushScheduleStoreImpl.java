package kr.moondeuk.api.push.repository;

import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;

/**
 * 쓰기는 REQUIRES_NEW 로 호출자 트랜잭션과 커밋 시점을 분리한다(DEV-536) — 채점 트랜잭션에
 * 합류하면 쓰기 실패가 커밋 직전 플러시로 미뤄져 {@code PushScheduleService}의 실패 삼킴
 * try-catch 를 지나친 뒤 터지고, 채점 전체를 롤백시킨다.
 */
@Repository
public class PushScheduleStoreImpl implements PushScheduleStore {

    private final PushScheduleJpaRepository jpa;

    public PushScheduleStoreImpl(PushScheduleJpaRepository jpa) {
        this.jpa = jpa;
    }

    @Override
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void upsert(String memberId, Instant nextDueAt) {
        jpa.upsertAtomic(memberId, nextDueAt, Instant.now());
    }

    @Override
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void delete(String memberId) {
        jpa.deleteByMemberIdBulk(memberId);
    }

    @Override
    public List<String> findDueMemberIds(Instant now) {
        return jpa.findAllByNextDueAtLessThanEqual(now).stream().map(e -> e.memberId).toList();
    }
}
