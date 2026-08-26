package kr.moondeuk.api.billing.infrastructure.persistence;

import kr.moondeuk.api.billing.domain.GenerationUsage;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;

public interface GenerationUsageJpaRepository extends JpaRepository<GenerationUsage, GenerationUsage.Key> {

    @Query("select u.fileCount from GenerationUsage u where u.memberId = :memberId and u.usageMonth = :usageMonth")
    Optional<Integer> findFileCount(@Param("memberId") String memberId, @Param("usageMonth") String usageMonth);

    // MySQL 전용 원자적 upsert — 읽고-더하고-쓰는 방식은 동시 잡 완료 시 갱신 유실이 난다.
    @Modifying
    @Query(value = """
            INSERT INTO generation_usage (member_id, usage_month, file_count)
            VALUES (:memberId, :usageMonth, :fileCount)
            ON DUPLICATE KEY UPDATE file_count = file_count + :fileCount
            """, nativeQuery = true)
    void addFileCount(@Param("memberId") String memberId, @Param("usageMonth") String usageMonth,
                      @Param("fileCount") int fileCount);
}
