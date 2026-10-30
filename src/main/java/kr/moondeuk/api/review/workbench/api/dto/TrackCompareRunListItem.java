package kr.moondeuk.api.review.workbench.api.dto;

import java.time.Instant;

import kr.moondeuk.api.review.workbench.domain.staged.TrackCompareRun;

// 트랙 비교 실행 목록 한 줄(DEV-630) — 콘솔 상단 목록용, 청크 결과는 싣지 않는다
public record TrackCompareRunListItem(String runId, String fileId, String fileName, String label, String status,
                                      boolean cacheHit, int chunkCount, Instant createdAt, Instant finishedAt) {

    public static TrackCompareRunListItem from(TrackCompareRun run) {
        return new TrackCompareRunListItem(run.runId(), run.fileId(), run.fileName(), run.label(), run.status().name(),
                run.cacheHit(), run.chunkCount(), run.createdAt(), run.finishedAt());
    }
}
