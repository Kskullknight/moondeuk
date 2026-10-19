package kr.moondeuk.api.review.report.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

interface FolderReportJpaRepository extends JpaRepository<FolderReportJpaEntity, String> {

    Optional<FolderReportJpaEntity> findByFolderIdAndCompletedAtIsNull(String folderId);

    List<FolderReportJpaEntity> findAllByFolderIdOrderByCycleNoDesc(String folderId);

    @Modifying
    @Query("DELETE FROM FolderReportJpaEntity r WHERE r.folderId IN :folderIds")
    void deleteAllByFolderIdIn(@Param("folderIds") List<String> folderIds);
}
