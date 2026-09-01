package kr.moondeuk.api.billing.infrastructure.persistence;

import kr.moondeuk.api.billing.domain.GenerationUsage;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;

public interface GenerationUsageJpaRepository extends JpaRepository<GenerationUsage, GenerationUsage.Key> {

    @Query("select u.fileCount from GenerationUsage u where u.memberId = :memberId and u.periodKey = :periodKey")
    Optional<Integer> findFileCount(@Param("memberId") String memberId, @Param("periodKey") String periodKey);

    // MySQL 전용 원자적 upsert — 읽고-더하고-쓰는 방식은 동시 잡 완료 시 갱신 유실이 난다.
    @Modifying
    @Query(value = """
            INSERT INTO generation_usage (member_id, period_key, file_count)
            VALUES (:memberId, :periodKey, :fileCount)
            ON DUPLICATE KEY UPDATE file_count = file_count + :fileCount
            """, nativeQuery = true)
    void addFileCount(@Param("memberId") String memberId, @Param("periodKey") String periodKey,
                      @Param("fileCount") int fileCount);

    // 예약 대상 행 보장 — 없으면 0으로 생성, 있으면 건드리지 않는다. 이어지는 조건부 UPDATE가
    // 행 잠금으로 직렬화되도록 먼저 행을 만든다.
    @Modifying
    @Query(value = """
            INSERT INTO generation_usage (member_id, period_key, file_count)
            VALUES (:memberId, :periodKey, 0)
            ON DUPLICATE KEY UPDATE file_count = file_count
            """, nativeQuery = true)
    void ensureRow(@Param("memberId") String memberId, @Param("periodKey") String periodKey);

    // 원자적 예약 — WHERE 가드가 한도 이내일 때만 증가한다. 조건 불충족이면 0행(초과) — matched/changed
    // 해석 차이(useAffectedRows)에 의존하지 않고 항상 신뢰 가능하다. 반환값 1이면 예약 성공.
    @Modifying
    @Query(value = """
            UPDATE generation_usage SET file_count = file_count + :fileCount
            WHERE member_id = :memberId AND period_key = :periodKey AND file_count + :fileCount <= :limit
            """, nativeQuery = true)
    int reserveWithinLimit(@Param("memberId") String memberId, @Param("periodKey") String periodKey,
                           @Param("fileCount") int fileCount, @Param("limit") int limit);

    // 예약 해제 — 실패/취소분 되돌리기. GREATEST로 0 미만 방지(기간 경계에서 음수 → 한도 오판 차단).
    @Modifying
    @Query(value = """
            UPDATE generation_usage SET file_count = GREATEST(file_count - :fileCount, 0)
            WHERE member_id = :memberId AND period_key = :periodKey
            """, nativeQuery = true)
    void releaseFileCount(@Param("memberId") String memberId, @Param("periodKey") String periodKey,
                          @Param("fileCount") int fileCount);
}
