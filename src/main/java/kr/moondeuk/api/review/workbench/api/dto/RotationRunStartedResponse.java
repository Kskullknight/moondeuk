package kr.moondeuk.api.review.workbench.api.dto;

import kr.moondeuk.api.review.workbench.domain.rotation.RotationRun;

// 회전 판정 시작 응답 — runId 로 GET /api/dev/rotation/runs/{runId} 를 폴링한다
public record RotationRunStartedResponse(String runId, String status) {

    public static RotationRunStartedResponse from(RotationRun run) {
        return new RotationRunStartedResponse(run.runId(), run.status().name());
    }
}
