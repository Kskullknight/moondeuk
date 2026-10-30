package kr.moondeuk.api.review.report.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

interface FolderReportJpaRepository extends JpaRepository<FolderReportJpaEntity, String> {

    Optional<FolderReportJpaEntity> findByFolderIdAndCompletedAtIsNull(String folderId);

    List<FolderReportJpaEntity> findAllByFolderIdOrderByCycleNoDesc(String folderId);

    List<FolderReportJpaEntity> findAllByFolderIdInOrderByCycleNoDesc(Collection<String> folderIds);

    @Modifying
    @Query("UPDATE FolderReportJpaEntity r SET r.completedAt = :completedAt "
            + "WHERE r.id = :reportId AND r.completedAt IS NULL")
    int completeIfInProgress(@Param("reportId") String reportId, @Param("completedAt") Instant completedAt);

    @Modifying
    @Query("DELETE FROM FolderReportJpaEntity r WHERE r.folderId IN :folderIds")
    void deleteAllByFolderIdIn(@Param("folderIds") List<String> folderIds);

    @Modifying
    @Query("DELETE FROM FolderReportJpaEntity r WHERE r.folderId = :folderId AND r.completedAt IS NULL")
    int deleteInProgress(@Param("folderId") String folderId);
}
