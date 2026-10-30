package kr.moondeuk.api.push.report.repository;

import jakarta.persistence.EntityManager;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public class ReportPushTargetReaderImpl implements ReportPushTargetReader {

    private final EntityManager em;

    public ReportPushTargetReaderImpl(EntityManager em) {
        this.em = em;
    }

    @Override
    public Optional<ReportPushTarget> findByFolderId(String folderId) {
        @SuppressWarnings("unchecked")
        List<Object[]> rows = em.createNativeQuery(
                        "SELECT member_id, name FROM quiz_folder WHERE folder_id = :folderId AND is_deleted = 0")
                .setParameter("folderId", folderId)
                .getResultList();
        return rows.stream().findFirst()
                .map(row -> new ReportPushTarget((String) row[0], (String) row[1]));
    }
}
