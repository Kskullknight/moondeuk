package kr.moondeuk.api.review.report.api.dto;

import java.time.Instant;
import java.util.List;

// 리포트 목록(DEV-631) — 완료된 회독만, 최근 완료 순. readAt null = 안 읽은 리포트(뱃지용).
public record FolderReportListResponse(List<Item> reports) {

    public record Item(String reportId, String folderId, String folderName, int cycleNo,
                       Instant periodStart, Instant completedAt, Instant readAt,
                       int totalCount, int correctCount) {
    }
}
