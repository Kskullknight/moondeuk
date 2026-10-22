package kr.moondeuk.api.review.report.domain;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface FolderReportRepository {

    /** 시작·완료·읽음 모두 같은 행에 반영한다(upsert). */
    FolderReport save(FolderReport report);

    Optional<FolderReport> findById(String reportId);

    /**
     * 진행 중일 때만 완료로 바꾼다(조건부 UPDATE).
     * @return 이번 호출이 완료시켰으면 true — 동시 판정·재시도 중 하나만 true 를 받는다.
     */
    boolean completeIfInProgress(String reportId, Instant completedAt);

    /** 진행 중 획독(completed_at IS NULL). 폴더당 하나. */
    Optional<FolderReport> findInProgress(String folderId);

    /** 폴더의 획독 기록을 cycle_no 내림차순으로. */
    List<FolderReport> findAllByFolderId(String folderId);

    void deleteAllByFolderIdIn(List<String> folderIds);
}
