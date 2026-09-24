package kr.moondeuk.api.push.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;

interface PushScheduleJpaRepository extends JpaRepository<PushScheduleJpaEntity, String> {

    List<PushScheduleJpaEntity> findAllByNextDueAtLessThanEqual(Instant now);

    // SELECT-후-INSERT(merge)는 동시 호출 시 PK 중복을 낸다(DEV-536) — DB가 원자적으로
    // 판단하는 upsert 한 문장으로 대체한다.
    @Modifying
    @Query(value = "INSERT INTO push_schedule (member_id, next_due_at, updated_at) "
            + "VALUES (:memberId, :nextDueAt, :updatedAt) "
            + "ON DUPLICATE KEY UPDATE next_due_at = VALUES(next_due_at), "
            + "updated_at = VALUES(updated_at)", nativeQuery = true)
    void upsertAtomic(@Param("memberId") String memberId,
                      @Param("nextDueAt") Instant nextDueAt,
                      @Param("updatedAt") Instant updatedAt);

    // deleteById는 findById-후-remove라 동시 삭제 시 낙관적 잠금 예외를 낸다(DEV-536) —
    // 영향 행 0건이어도 조용히 끝나는 벌크 삭제로 대체한다.
    @Modifying
    @Query("DELETE FROM PushScheduleJpaEntity e WHERE e.memberId = :memberId")
    void deleteByMemberIdBulk(@Param("memberId") String memberId);
}
