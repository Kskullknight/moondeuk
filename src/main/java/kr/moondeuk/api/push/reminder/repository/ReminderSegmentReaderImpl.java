package kr.moondeuk.api.push.reminder.repository;

import jakarta.persistence.EntityManager;
import kr.moondeuk.api.push.reminder.domain.ReminderType;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;

@Repository
public class ReminderSegmentReaderImpl implements ReminderSegmentReader {

    private static final String ALERT_TOKEN_EXISTS =
            "EXISTS (SELECT 1 FROM push_token t WHERE t.member_id = m.member_id "
                    + "AND t.kind IN ('APNS_ALERT', 'FCM')) ";

    private static final String REMINDER_ENABLED =
            "NOT EXISTS (SELECT 1 FROM reminder_setting s WHERE s.member_id = m.member_id "
                    + "AND s.enabled = 0) ";

    private final EntityManager em;

    public ReminderSegmentReaderImpl(EntityManager em) {
        this.em = em;
    }

    @Override
    @SuppressWarnings("unchecked")
    public List<String> findSignupTargets(Instant dayStart, Instant dayEnd) {
        return em.createNativeQuery(
                        "SELECT m.member_id FROM member m "
                                + "WHERE m.created_at >= :dayStart AND m.created_at < :dayEnd "
                                + "AND m.deleted_at IS NULL "
                                + "AND NOT EXISTS (SELECT 1 FROM quiz_folder f WHERE f.member_id = m.member_id "
                                + "    AND f.is_example = 0 AND f.is_deleted = 0) "
                                + "AND NOT EXISTS (SELECT 1 FROM reminder_log r WHERE r.member_id = m.member_id "
                                + "    AND r.kind = :signupKind) "
                                + "AND " + REMINDER_ENABLED
                                + "AND " + ALERT_TOKEN_EXISTS)
                .setParameter("dayStart", dayStart)
                .setParameter("dayEnd", dayEnd)
                .setParameter("signupKind", ReminderType.SIGNUP_KIND)
                .getResultList();
    }

    @Override
    @SuppressWarnings("unchecked")
    public List<LapsedReviewer> findLapsedReviewers(Instant dayStart, Instant dayEnd, Instant now) {
        List<Object[]> rows = em.createNativeQuery(
                        "SELECT m.member_id, "
                                + "  (SELECT COUNT(*) FROM review_card c "
                                + "   JOIN quiz q2 ON c.quiz_id = q2.quiz_id "
                                + "   JOIN quiz_folder f2 ON q2.folder_id = f2.folder_id "
                                + "   WHERE f2.member_id = m.member_id "
                                + "   AND q2.active = 1 AND q2.is_deleted = 0 "
                                + "   AND f2.active = 1 AND f2.is_deleted = 0 "
                                + "   AND c.due_at <= :now) AS due_count, "
                                + "  MAX(l.reviewed_at) AS last_reviewed_at "
                                + "FROM review_log l "
                                + "JOIN quiz q ON l.quiz_id = q.quiz_id "
                                + "JOIN quiz_folder f ON q.folder_id = f.folder_id "
                                + "JOIN member m ON m.member_id = f.member_id "
                                + "WHERE m.deleted_at IS NULL "
                                + "AND " + REMINDER_ENABLED
                                + "AND " + ALERT_TOKEN_EXISTS
                                + "GROUP BY m.member_id "
                                + "HAVING MAX(l.reviewed_at) >= :dayStart AND MAX(l.reviewed_at) < :dayEnd")
                .setParameter("now", now)
                .setParameter("dayStart", dayStart)
                .setParameter("dayEnd", dayEnd)
                .getResultList();
        return rows.stream()
                .map(row -> new LapsedReviewer(
                        (String) row[0],
                        ((Number) row[1]).longValue(),
                        toInstant(row[2])))
                .toList();
    }

    @Override
    @SuppressWarnings("unchecked")
    public List<String> findBroadcastTargets() {
        return em.createNativeQuery(
                        "SELECT m.member_id FROM member m "
                                + "WHERE m.deleted_at IS NULL "
                                + "AND " + REMINDER_ENABLED
                                + "AND " + ALERT_TOKEN_EXISTS)
                .getResultList();
    }

    /** Hibernate 6 는 MySQL TIMESTAMP 집계를 LocalDateTime 으로 돌려준다(dev 실측 ClassCastException, 2026-10-02). */
    private static Instant toInstant(Object value) {
        if (value instanceof Timestamp timestamp) {
            return timestamp.toInstant();
        }
        return ((LocalDateTime) value).atZone(ZoneOffset.UTC).toInstant();
    }
}
