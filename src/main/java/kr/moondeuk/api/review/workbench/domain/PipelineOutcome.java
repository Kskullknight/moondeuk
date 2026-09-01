package kr.moondeuk.api.review.workbench.domain;

// 파이프라인 하나의 실행 결과 — 성공이면 result, 실패면 error(예외 클래스 + 메시지). 한 파이프라인의 실패가 다른 파이프라인을 막지 않는다.
public record PipelineOutcome(PipelineStatus status, PipelineResult result, String error, long durationMs) {

    public static PipelineOutcome running() {
        return new PipelineOutcome(PipelineStatus.RUNNING, null, null, 0L);
    }

    public static PipelineOutcome succeeded(PipelineResult result, long durationMs) {
        return new PipelineOutcome(PipelineStatus.SUCCEEDED, result, null, durationMs);
    }

    public static PipelineOutcome failed(Throwable error, long durationMs) {
        return new PipelineOutcome(PipelineStatus.FAILED, null,
                error.getClass().getSimpleName() + ": " + error.getMessage(), durationMs);
    }

    public boolean isSucceeded() {
        return status == PipelineStatus.SUCCEEDED;
    }
}
