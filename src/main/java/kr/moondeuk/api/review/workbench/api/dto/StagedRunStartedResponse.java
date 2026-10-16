package kr.moondeuk.api.review.workbench.api.dto;

import kr.moondeuk.api.review.workbench.domain.staged.StagedRun;

// 단계 파이프라인 시작 응답 — runId 로 GET /api/dev/staged/runs/{runId} 를 폴링한다
public record StagedRunStartedResponse(String runId, String status) {

    public static StagedRunStartedResponse from(StagedRun run) {
        return new StagedRunStartedResponse(run.runId(), run.status().name());
    }
}
