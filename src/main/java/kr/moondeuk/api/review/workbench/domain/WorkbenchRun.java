package kr.moondeuk.api.review.workbench.domain;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

// 워크벤치 실행 1건 — 불변. 상태 변경은 새 인스턴스를 만들고 레지스트리가 원자적으로 교체한다 (병렬 파이프라인이 공유 상태를 안 만짐).
// outcomes는 요청한 모든 파이프라인 id를 키로 가진다(시작 시 RUNNING). metrics는 완료 시 SUCCEEDED 파이프라인만.
// costs는 사용자가 LangSmith에서 불러왔을 때만 채워진다.
public record WorkbenchRun(
        String runId,
        String memberId,
        String fileId,
        String summaryModelId,
        List<String> pipelineIds,
        int chunkCount,
        RunStatus status,
        Map<String, PipelineOutcome> outcomes,
        Map<String, PipelineMetrics> metrics,
        Map<String, PipelineCost> costs,
        Instant createdAt,
        Instant finishedAt,
        String error,
        String persistError
) {

    public static WorkbenchRun start(String runId, String memberId, String fileId, String summaryModelId,
                                     List<String> pipelineIds, int chunkCount, Instant now) {
        Map<String, PipelineOutcome> outcomes = new LinkedHashMap<>();
        pipelineIds.forEach(id -> outcomes.put(id, PipelineOutcome.running()));
        return new WorkbenchRun(runId, memberId, fileId, summaryModelId, List.copyOf(pipelineIds), chunkCount,
                RunStatus.RUNNING, Map.copyOf(outcomes), Map.of(), Map.of(), now, null, null, null);
    }

    public WorkbenchRun withOutcome(String pipelineId, PipelineOutcome outcome) {
        Map<String, PipelineOutcome> next = new LinkedHashMap<>(outcomes);
        next.put(pipelineId, outcome);
        return new WorkbenchRun(runId, memberId, fileId, summaryModelId, pipelineIds, chunkCount, status,
                Map.copyOf(next), metrics, costs, createdAt, finishedAt, error, persistError);
    }

    // LangSmith에서 불러온 비용 — 내보내기 지연 때문에 여러 번 갱신될 수 있다
    public WorkbenchRun withCosts(Map<String, PipelineCost> costs) {
        return new WorkbenchRun(runId, memberId, fileId, summaryModelId, pipelineIds, chunkCount, status,
                outcomes, metrics, Map.copyOf(costs), createdAt, finishedAt, error, persistError);
    }

    public WorkbenchRun completed(Map<String, PipelineMetrics> metrics, Instant now) {
        return new WorkbenchRun(runId, memberId, fileId, summaryModelId, pipelineIds, chunkCount,
                RunStatus.COMPLETED, outcomes, Map.copyOf(metrics), costs, createdAt, now, error, persistError);
    }

    public WorkbenchRun failed(String error, Instant now) {
        return new WorkbenchRun(runId, memberId, fileId, summaryModelId, pipelineIds, chunkCount,
                RunStatus.FAILED, outcomes, metrics, costs, createdAt, now, error, persistError);
    }

    public WorkbenchRun withPersistError(String persistError) {
        return new WorkbenchRun(runId, memberId, fileId, summaryModelId, pipelineIds, chunkCount, status,
                outcomes, metrics, costs, createdAt, finishedAt, error, persistError);
    }

    public boolean isOwnedBy(String memberId) {
        return this.memberId.equals(memberId);
    }
}
