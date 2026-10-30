package kr.moondeuk.api.push.repository;

import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;

/**
 * 쓰기는 호출자가 <b>트랜잭션 밖에서</b> 부르는 것이 계약이다(DEV-609) — 그래야 짧은 자기 트랜잭션으로
 * 커넥션 1개를 빌렸다 바로 돌려준다. 예전엔 REQUIRES_NEW 로 채점 트랜잭션과 커밋을 분리했는데(DEV-536),
 * 채점이 커넥션 1개를 쥔 채 여기서 두 번째를 요구해 풀 크기만큼 채점이 겹치면 전원이 서로를 기다리는
 * 풀 교착을 냈다(부하테스트 A-2). 채점은 컨트롤러가 커밋 뒤 순차로 부르고, 생성·토큰 등록·발사 스케줄러는
 * 원래 트랜잭션 밖이다. {@code MemberPurgeService} 의 삭제만 purge 트랜잭션에 합류한다 — 삭제 실패 시
 * 회원 정리도 함께 되돌리는 것이 의도.
 *
 * <p>{@code @Transactional} 자체는 남겨야 한다 — 없으면 Spring Data 기본 readOnly 트랜잭션을 타서
 * MySQL 이 DML 을 거부한다.
 */
@Repository
public class PushScheduleStoreImpl implements PushScheduleStore {

    private final PushScheduleJpaRepository jpa;

    public PushScheduleStoreImpl(PushScheduleJpaRepository jpa) {
        this.jpa = jpa;
    }

    @Override
    @Transactional
    public void upsert(String memberId, Instant nextDueAt) {
        jpa.upsertAtomic(memberId, nextDueAt, Instant.now());
    }

    @Override
    @Transactional
    public void delete(String memberId) {
        jpa.deleteByMemberIdBulk(memberId);
    }

    @Override
    public List<String> findDueMemberIds(Instant now) {
        return jpa.findAllByNextDueAtLessThanEqual(now).stream().map(e -> e.memberId).toList();
    }
}
