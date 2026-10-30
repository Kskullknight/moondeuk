package kr.moondeuk.api.review.report.repository;

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import kr.moondeuk.api.review.report.domain.ReportFreeTrialRepository;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

// 엔티티 없이 네이티브 쿼리 — 행이 (회원, 리포트) 한 쌍뿐이고, INSERT IGNORE 로 PK 충돌을 예외 없이 흘려야
// 트랜잭션이 rollback-only 로 바뀌지 않는다(FolderReportQueryReader 와 같은 OSIV EntityManager 재사용).
@Repository
public class ReportFreeTrialRepositoryImpl implements ReportFreeTrialRepository {

    @PersistenceContext
    private EntityManager entityManager;

    @Override
    public Optional<String> findReportId(String memberId) {
        @SuppressWarnings("unchecked")
        List<String> ids = entityManager
                .createNativeQuery("SELECT report_id FROM report_free_trial WHERE member_id = :memberId")
                .setParameter("memberId", memberId)
                .getResultList();
        return ids.stream().findFirst();
    }

    @Override
    @Transactional
    public boolean claim(String memberId, String reportId, Instant now) {
        return entityManager
                .createNativeQuery("INSERT IGNORE INTO report_free_trial (member_id, report_id, created_at) "
                        + "VALUES (:memberId, :reportId, :now)")
                .setParameter("memberId", memberId)
                .setParameter("reportId", reportId)
                .setParameter("now", Timestamp.from(now))
                .executeUpdate() == 1;
    }

    @Override
    public boolean regenerationUsed(String memberId) {
        Number used = (Number) entityManager
                .createNativeQuery("SELECT COUNT(*) FROM report_free_trial "
                        + "WHERE member_id = :memberId AND regenerated_at IS NOT NULL")
                .setParameter("memberId", memberId)
                .getSingleResult();
        return used.longValue() > 0;
    }

    @Override
    @Transactional
    public void markRegenerated(String memberId, Instant now) {
        // UTC 벽시계로 바인딩 — Timestamp.from 은 JVM 타임존으로 직렬화된다(FolderReportQueryReader 와 동일 규칙).
        entityManager.createNativeQuery("UPDATE report_free_trial SET regenerated_at = :now WHERE member_id = :memberId")
                .setParameter("now", java.time.LocalDateTime.ofInstant(now, java.time.ZoneOffset.UTC))
                .setParameter("memberId", memberId)
                .executeUpdate();
    }

    @Override
    @Transactional
    public void deleteByMemberId(String memberId) {
        entityManager.createNativeQuery("DELETE FROM report_free_trial WHERE member_id = :memberId")
                .setParameter("memberId", memberId)
                .executeUpdate();
    }
}
