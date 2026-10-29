package kr.moondeuk.api.review.report.repository;

import kr.moondeuk.api.review.report.domain.FolderReport;
import kr.moondeuk.api.review.report.domain.FolderReportRepository;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

@Repository
public class FolderReportRepositoryImpl implements FolderReportRepository {

    private final FolderReportJpaRepository jpa;

    public FolderReportRepositoryImpl(FolderReportJpaRepository jpa) {
        this.jpa = jpa;
    }

    @Override
    public FolderReport save(FolderReport report) {
        jpa.save(FolderReportJpaEntity.from(report));
        return report;
    }

    @Override
    @Transactional
    public boolean completeIfInProgress(String reportId, Instant completedAt) {
        return jpa.completeIfInProgress(reportId, completedAt) == 1;
    }

    @Override
    public Optional<FolderReport> findById(String reportId) {
        return jpa.findById(reportId).map(FolderReportJpaEntity::toReport);
    }

    @Override
    public Optional<FolderReport> findInProgress(String folderId) {
        return jpa.findByFolderIdAndCompletedAtIsNull(folderId).map(FolderReportJpaEntity::toReport);
    }

    @Override
    public List<FolderReport> findAllByFolderId(String folderId) {
        return jpa.findAllByFolderIdOrderByCycleNoDesc(folderId).stream().map(FolderReportJpaEntity::toReport).toList();
    }

    @Override
    public List<FolderReport> findAllByFolderIdIn(Collection<String> folderIds) {
        if (folderIds.isEmpty()) {
            return List.of();
        }
        return jpa.findAllByFolderIdInOrderByCycleNoDesc(folderIds).stream().map(FolderReportJpaEntity::toReport)
                .toList();
    }

    @Override
    @Transactional
    public int deleteInProgress(String folderId) {
        return jpa.deleteInProgress(folderId);
    }

    @Override
    public void deleteAllByFolderIdIn(List<String> folderIds) {
        if (!folderIds.isEmpty()) {
            jpa.deleteAllByFolderIdIn(folderIds);
        }
    }
}
