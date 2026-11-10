package kr.moondeuk.api.league.repository;

import jakarta.persistence.EntityManager;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

// 엔티티 없이 네이티브로 — 행 하나짜리 기록이라 매핑을 늘리지 않는다.
@Repository
public class LeagueImportRepositoryImpl implements LeagueImportRepository {
    private final EntityManager em;

    public LeagueImportRepositoryImpl(EntityManager em) {
        this.em = em;
    }

    @Override
    @SuppressWarnings("unchecked")
    public Optional<String> findFolderId(String leagueId, String memberId) {
        List<String> rows = em.createNativeQuery(
                        "SELECT folder_id FROM league_import WHERE league_id = :leagueId AND member_id = :memberId")
                .setParameter("leagueId", leagueId)
                .setParameter("memberId", memberId)
                .getResultList();
        return rows.stream().findFirst();
    }

    @Override
    @Transactional
    public void upsert(String leagueId, String memberId, String folderId, Instant now) {
        em.createNativeQuery("INSERT INTO league_import (league_id, member_id, folder_id, created_at) "
                        + "VALUES (:leagueId, :memberId, :folderId, :now) "
                        + "ON DUPLICATE KEY UPDATE folder_id = VALUES(folder_id), created_at = VALUES(created_at)")
                .setParameter("leagueId", leagueId)
                .setParameter("memberId", memberId)
                .setParameter("folderId", folderId)
                .setParameter("now", Timestamp.from(now))
                .executeUpdate();
    }
}
