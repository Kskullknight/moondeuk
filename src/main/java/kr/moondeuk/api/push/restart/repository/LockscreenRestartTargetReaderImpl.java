package kr.moondeuk.api.push.restart.repository;

import jakarta.persistence.EntityManager;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

@Repository
public class LockscreenRestartTargetReaderImpl implements LockscreenRestartTargetReader {

    private final EntityManager em;

    public LockscreenRestartTargetReaderImpl(EntityManager em) {
        this.em = em;
    }

    @Override
    @SuppressWarnings("unchecked")
    public List<String> findTargetMemberIds(Instant activeSince) {
        return em.createNativeQuery(
                        "SELECT DISTINCT t.member_id FROM push_token t "
                                + "JOIN member m ON m.member_id = t.member_id "
                                + "WHERE t.kind = 'LA_RESTART' AND m.deleted_at IS NULL "
                                + "AND (t.updated_at >= :since OR EXISTS ("
                                + "  SELECT 1 FROM review_log l "
                                + "  JOIN quiz q ON l.quiz_id = q.quiz_id "
                                + "  JOIN quiz_folder f ON q.folder_id = f.folder_id "
                                + "  WHERE f.member_id = t.member_id AND l.reviewed_at >= :since))")
                .setParameter("since", activeSince)
                .getResultList();
    }

    @Override
    @SuppressWarnings("unchecked")
    public Optional<String> findFolderId(String quizId) {
        List<String> rows = em.createNativeQuery("SELECT folder_id FROM quiz WHERE quiz_id = :quizId")
                .setParameter("quizId", quizId)
                .getResultList();
        return rows.stream().findFirst();
    }
}
