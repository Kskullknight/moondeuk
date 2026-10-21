package kr.moondeuk.api.review.workbench.api.dto;

import java.time.Instant;
import java.util.List;

import kr.moondeuk.api.review.workbench.domain.staged.TrackCompareRun;
import kr.moondeuk.api.review.workbench.domain.staged.TrackCompareRun.ChunkPair;
import kr.moondeuk.api.review.workbench.domain.staged.TrackCompareRun.Summary;

// 트랙 비교 실행 응답(DEV-630) — 청크마다 원문·쪽·off/on 결과(ChunkOutcome 그대로)와 요약. 소유자 ID 는 내보내지 않는다
public record TrackCompareRunResponse(String runId, String fileId, String fileName, String label, String status,
                                      boolean cacheHit, int chunkCount, List<ChunkPair> chunks, Summary summary,
                                      String error, Instant createdAt, Instant finishedAt) {

    public static TrackCompareRunResponse from(TrackCompareRun run) {
        return new TrackCompareRunResponse(run.runId(), run.fileId(), run.fileName(), run.label(), run.status().name(),
                run.cacheHit(), run.chunkCount(), run.chunks(), run.summary(), run.error(), run.createdAt(),
                run.finishedAt());
    }
}
