package kr.moondeuk.api.review.report.repository;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import kr.moondeuk.api.review.report.domain.FolderReport;

import java.time.Instant;

@Entity
@Table(name = "folder_report")
class FolderReportJpaEntity {

    @Id
    @Column(name = "report_id", length = 36)
    String id;

    @Column(name = "folder_id", nullable = false, length = 36)
    String folderId;

    @Column(name = "cycle_no", nullable = false)
    int cycleNo;

    @Column(name = "period_start", nullable = false)
    Instant periodStart;

    // NULL = 진행 중 획독
    @Column(name = "completed_at")
    Instant completedAt;

    // NULL = 아직 열지 않은 리포트
    @Column(name = "read_at")
    Instant readAt;

    protected FolderReportJpaEntity() {
    }

    static FolderReportJpaEntity from(FolderReport r) {
        FolderReportJpaEntity e = new FolderReportJpaEntity();
        e.id = r.getId();
        e.folderId = r.getFolderId();
        e.cycleNo = r.getCycleNo();
        e.periodStart = r.getPeriodStart();
        e.completedAt = r.getCompletedAt();
        e.readAt = r.getReadAt();
        return e;
    }

    FolderReport toReport() {
        return FolderReport.reconstitute(id, folderId, cycleNo, periodStart, completedAt, readAt);
    }
}
