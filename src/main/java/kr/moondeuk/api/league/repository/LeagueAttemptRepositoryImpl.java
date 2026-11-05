package kr.moondeuk.api.league.repository;

import jakarta.persistence.EntityManager;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import kr.moondeuk.api.league.domain.LeagueAttempt;
import kr.moondeuk.api.league.domain.LeagueRanking.ParticipantStats;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

// 네이티브 SQL 은 EntityManager 로 — 요청의 OSIV EntityManager 가 쥔 커넥션을 재사용해 한 요청이 커넥션 2개를
// 겹쳐 쥐는 풀 교착(DEV-609 교훈, FolderReportQueryReader 와 같은 이유)을 피한다.
@Repository
public class LeagueAttemptRepositoryImpl implements LeagueAttemptRepository {
    // 큐·채점이 빼는 문항(삭제·비활성)은 집계에서도 뺀다.
    private static final String ACTIVE_QUIZ_JOIN =
            "JOIN quiz q ON q.quiz_id = a.quiz_id AND q.is_deleted = 0 AND q.active = 1 ";

    private final LeagueAttemptJpaRepository jpa;
    private final EntityManager em;

    public LeagueAttemptRepositoryImpl(LeagueAttemptJpaRepository jpa, EntityManager em) {
        this.jpa = jpa;
        this.em = em;
    }

    // 네이티브 쓰기는 트랜잭션이 필요하다 — 호출자 트랜잭션이 있으면 합류, 없으면 자체 트랜잭션.
    @Override
    @Transactional
    public boolean insert(LeagueAttempt a) {
        int inserted = em.createNativeQuery("INSERT IGNORE INTO league_attempt "
                        + "(league_id, member_id, quiz_id, selected_choice, correct, elapsed_ms, answered_at) "
                        + "VALUES (:leagueId, :memberId, :quizId, :selectedChoice, :correct, :elapsedMs, :answeredAt)")
                .setParameter("leagueId", a.getLeagueId())
                .setParameter("memberId", a.getMemberId())
                .setParameter("quizId", a.getQuizId())
                .setParameter("selectedChoice", a.getSelectedChoice())
                .setParameter("correct", a.isCorrect())
                .setParameter("elapsedMs", a.getElapsedMs())
                .setParameter("answeredAt", a.getAnsweredAt())
                .executeUpdate();
        return inserted == 1;
    }

    @Override
    public Set<String> findAttemptedQuizIds(String leagueId, String memberId) {
        return Set.copyOf(jpa.findQuizIds(leagueId, memberId));
    }

    @Override
    public Progress progress(String leagueId, String memberId) {
        Object[] row = (Object[]) em.createNativeQuery(
                        "SELECT COUNT(*), COALESCE(SUM(a.correct), 0), COALESCE(SUM(a.elapsed_ms), 0) "
                                + "FROM league_attempt a " + ACTIVE_QUIZ_JOIN
                                + "WHERE a.league_id = :leagueId AND a.member_id = :memberId")
                .setParameter("leagueId", leagueId)
                .setParameter("memberId", memberId)
                .getSingleResult();
        return new Progress(((Number) row[0]).longValue(), ((Number) row[1]).longValue(), ((Number) row[2]).longValue());
    }

    @Override
    @SuppressWarnings("unchecked")
    public List<ParticipantStats> stats(String leagueId) {
        List<Object[]> rows = em.createNativeQuery(
                        "SELECT p.member_id, p.nickname, p.joined_at, "
                                + "  COALESCE(s.correct_count, 0), COALESCE(s.solved_count, 0), COALESCE(s.elapsed_sum, 0) "
                                + "FROM league_participant p "
                                + "JOIN member m ON m.member_id = p.member_id AND m.deleted_at IS NULL "
                                + "LEFT JOIN ("
                                + "  SELECT a.league_id, a.member_id, SUM(a.correct) AS correct_count, "
                                + "         COUNT(*) AS solved_count, SUM(a.elapsed_ms) AS elapsed_sum "
                                + "  FROM league_attempt a " + ACTIVE_QUIZ_JOIN
                                + "  WHERE a.league_id = :leagueId GROUP BY a.league_id, a.member_id"
                                + ") s ON s.league_id = p.league_id AND s.member_id = p.member_id "
                                + "WHERE p.league_id = :leagueId "
                                + "ORDER BY p.joined_at ASC")
                .setParameter("leagueId", leagueId)
                .getResultList();
        List<ParticipantStats> stats = new ArrayList<>(rows.size());
        for (Object[] r : rows) {
            stats.add(new ParticipantStats((String) r[0], (String) r[1], toInstant(r[2]),
                    ((Number) r[3]).longValue(), ((Number) r[4]).longValue(), ((Number) r[5]).longValue()));
        }
        return stats;
    }

    // Hibernate 6 네이티브 쿼리는 timestamp 컬럼을 UTC 벽시계(LocalDateTime)로 돌려준다(FolderReportQueryReader 와 동일).
    private static Instant toInstant(Object column) {
        if (column instanceof Timestamp timestamp) {
            return timestamp.toInstant();
        }
        if (column instanceof LocalDateTime wallClock) {
            return wallClock.toInstant(ZoneOffset.UTC);
        }
        return (Instant) column;
    }
}
