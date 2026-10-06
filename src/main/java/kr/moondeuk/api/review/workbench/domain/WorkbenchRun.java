package kr.moondeuk.api.review.workbench.domain;

import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

// 워크벤치 실행 1건 — 불변. outcomes는 슬롯 순서를 보존한다(응답·UI 열 순서). 상태 변경은 새 인스턴스를 만들고 레지스트리가 원자적으로 교체한다 (병렬 파이프라인이 공유 상태를 안 만짐).
// outcomes는 요청한 모든 슬롯 키를 가진다(시작 시 RUNNING). pipelineIds는 슬롯 키 목록, slots는 키별 파이프라인·옵션. metrics는 완료 시 SUCCEEDED 파이프라인만.
// costs는 사용자가 LangSmith에서 불러왔을 때만, grades(슬롯 키 → 문항 인덱스 → PASS|FAIL)는 사용자가 채점했을 때만 채워진다. split은 실행 단위 청킹 오버라이드(null=기본값), label은 사용자 메모.
// chunkCount 는 md·txt 분할 청크 수. 텍스트 변환(pdf·ppt·pptx) 실행은 슬롯마다 변환 모델이 달라 청크 세트가 다를 수 있어 slotChunkCounts(슬롯 키 → 청크 수)에 기록하고
// chunkCount 는 그 최대값이다(시작 시 0). transcribeModelId 는 슬롯 옵션이 비었을 때 쓰는 실행 기본 변환 모델.
public record WorkbenchRun(
        String runId,
        String memberId,
        String fileId,
        String summaryModelId,
        List<String> pipelineIds,
        List<RunSlot> slots,
        int chunkCount,
        Map<String, Integer> slotChunkCounts,
        SplitOptions split,
        String label,
        String transcribeModelId,
        RunStatus status,
        Map<String, PipelineOutcome> outcomes,
        Map<String, PipelineMetrics> metrics,
        Map<String, PipelineCost> costs,
        Map<String, Map<String, String>> grades,
        Instant createdAt,
        Instant finishedAt,
        String error,
        String persistError
) {

    // 옛 형식 — 파이프라인 id마다 옵션 없는 슬롯 하나
    public static WorkbenchRun start(String runId, String memberId, String fileId, String summaryModelId,
                                     List<String> pipelineIds, int chunkCount, Instant now) {
        return startSlots(runId, memberId, fileId, summaryModelId, RunSlot.fromPipelines(pipelineIds, Map.of()),
                chunkCount, now);
    }

    // slots는 키가 부여된 상태여야 한다 (RunSlot.assignKeys)
    public static WorkbenchRun startSlots(String runId, String memberId, String fileId, String summaryModelId,
                                          List<RunSlot> slots, int chunkCount, Instant now) {
        Map<String, PipelineOutcome> outcomes = new LinkedHashMap<>();
        List<String> keys = new java.util.ArrayList<>();
        for (RunSlot slot : slots) {
            if (outcomes.put(slot.key(), PipelineOutcome.running()) != null) {
                throw new IllegalArgumentException("슬롯 키 중복: " + slot.key());
            }
            keys.add(slot.key());
        }
        return new WorkbenchRun(runId, memberId, fileId, summaryModelId, List.copyOf(keys), List.copyOf(slots),
                chunkCount, Map.of(), null, null, null, RunStatus.RUNNING, Collections.unmodifiableMap(new LinkedHashMap<>(outcomes)), Map.of(), Map.of(), Map.of(), now, null,
                null, null);
    }

    public WorkbenchRun withOutcome(String pipelineId, PipelineOutcome outcome) {
        Map<String, PipelineOutcome> next = new LinkedHashMap<>(outcomes);
        next.put(pipelineId, outcome);
        return new WorkbenchRun(runId, memberId, fileId, summaryModelId, pipelineIds, slots, chunkCount, slotChunkCounts, split, label, transcribeModelId, status,
                Collections.unmodifiableMap(next), metrics, costs, grades, createdAt, finishedAt, error, persistError);
    }

    // 텍스트 변환(pdf·ppt·pptx)은 오케스트레이션에서 청크가 만들어져 시작 시점엔 0 — 변환 모델 그룹이 끝날 때마다 그 슬롯들의 청크 수를 채우고
    // 실행 청크 수(chunkCount)는 슬롯별 최대값으로 갱신한다
    public WorkbenchRun withSlotChunkCounts(java.util.Collection<String> slotKeys, int count) {
        Map<String, Integer> next = new LinkedHashMap<>(slotChunkCounts);
        slotKeys.forEach(key -> next.put(key, count));
        int max = next.values().stream().mapToInt(Integer::intValue).max().orElse(chunkCount);
        return new WorkbenchRun(runId, memberId, fileId, summaryModelId, pipelineIds, slots, Math.max(chunkCount, max),
                Collections.unmodifiableMap(next), split, label, transcribeModelId, status,
                outcomes, metrics, costs, grades, createdAt, finishedAt, error, persistError);
    }

    // 슬롯이 실제로 쓴 청크 수 — 슬롯별 기록이 없으면(md·txt) 실행 청크 수
    public int chunkCountOf(String slotKey) {
        return slotChunkCounts.getOrDefault(slotKey, chunkCount);
    }

    // LangSmith에서 불러온 비용 — 내보내기 지연 때문에 여러 번 갱신될 수 있다
    public WorkbenchRun withCosts(Map<String, PipelineCost> costs) {
        return new WorkbenchRun(runId, memberId, fileId, summaryModelId, pipelineIds, slots, chunkCount, slotChunkCounts, split, label, transcribeModelId, status,
                outcomes, metrics, Map.copyOf(costs), grades, createdAt, finishedAt, error, persistError);
    }

    public WorkbenchRun completed(Map<String, PipelineMetrics> metrics, Instant now) {
        return new WorkbenchRun(runId, memberId, fileId, summaryModelId, pipelineIds, slots, chunkCount, slotChunkCounts, split, label, transcribeModelId,
                RunStatus.COMPLETED, outcomes, Map.copyOf(metrics), costs, grades, createdAt, now, error, persistError);
    }

    public WorkbenchRun failed(String error, Instant now) {
        return new WorkbenchRun(runId, memberId, fileId, summaryModelId, pipelineIds, slots, chunkCount, slotChunkCounts, split, label, transcribeModelId,
                RunStatus.FAILED, outcomes, metrics, costs, grades, createdAt, now, error, persistError);
    }

    public WorkbenchRun withPersistError(String persistError) {
        return new WorkbenchRun(runId, memberId, fileId, summaryModelId, pipelineIds, slots, chunkCount, slotChunkCounts, split, label, transcribeModelId, status,
                outcomes, metrics, costs, grades, createdAt, finishedAt, error, persistError);
    }

    // 실행 조건 기록 — 시작 직후 1회 (파일 JSON에 남긴다)
    public WorkbenchRun withSplit(SplitOptions split) {
        return new WorkbenchRun(runId, memberId, fileId, summaryModelId, pipelineIds, slots, chunkCount, slotChunkCounts, split, label, transcribeModelId, status,
                outcomes, metrics, costs, grades, createdAt, finishedAt, error, persistError);
    }

    // 사용자가 붙인 실행 메모 — 과거 결과를 구분하는 용도
    // pdf·ppt·pptx 실행에서 실제로 쓴 텍스트 변환 모델(md·txt 는 null) — 모델을 바꿔 비교한 결과 파일을 구분한다
    public WorkbenchRun withTranscribeModelId(String transcribeModelId) {
        return new WorkbenchRun(runId, memberId, fileId, summaryModelId, pipelineIds, slots, chunkCount, slotChunkCounts, split, label, transcribeModelId, status,
                outcomes, metrics, costs, grades, createdAt, finishedAt, error, persistError);
    }

    public WorkbenchRun withLabel(String label) {
        return new WorkbenchRun(runId, memberId, fileId, summaryModelId, pipelineIds, slots, chunkCount, slotChunkCounts, split, label, transcribeModelId, status,
                outcomes, metrics, costs, grades, createdAt, finishedAt, error, persistError);
    }

    // 사람 채점 — 슬롯 키 → 문항 인덱스(0-base, 문자열) → "PASS" | "FAIL". 통째 교체.
    public WorkbenchRun withGrades(Map<String, Map<String, String>> grades) {
        Map<String, Map<String, String>> copied = new LinkedHashMap<>();
        grades.forEach((slot, verdicts) -> copied.put(slot, Collections.unmodifiableMap(new LinkedHashMap<>(verdicts))));
        return new WorkbenchRun(runId, memberId, fileId, summaryModelId, pipelineIds, slots, chunkCount, slotChunkCounts, split, label, transcribeModelId,
                status, outcomes, metrics, costs, Collections.unmodifiableMap(copied), createdAt, finishedAt, error,
                persistError);
    }

    public boolean isOwnedBy(String memberId) {
        return this.memberId.equals(memberId);
    }
}
