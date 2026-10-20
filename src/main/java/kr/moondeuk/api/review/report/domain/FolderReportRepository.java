package kr.moondeuk.api.review.report.domain;

import java.util.List;
import java.util.Optional;

public interface FolderReportRepository {

    /** 시작·완료·읽음 모두 같은 행에 반영한다(upsert). */
    FolderReport save(FolderReport report);

    Optional<FolderReport> findById(String reportId);

    /** 진행 중 획독(completed_at IS NULL). 폴더당 하나. */
    Optional<FolderReport> findInProgress(String folderId);

    /** 폴더의 획독 기록을 cycle_no 내림차순으로. */
    List<FolderReport> findAllByFolderId(String folderId);

    void deleteAllByFolderIdIn(List<String> folderIds);
}
