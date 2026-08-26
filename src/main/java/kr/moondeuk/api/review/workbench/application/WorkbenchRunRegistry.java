package kr.moondeuk.api.review.workbench.application;

import kr.moondeuk.api.review.workbench.domain.WorkbenchRun;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.UnaryOperator;

// 프로세스 로컬 실행 저장소 — 실험 도구라 DB 없이 메모리에만 둔다 (재시작 시 소실, 파일 덤프는 별도).
// 실행 레코드는 불변이라 갱신은 computeIfPresent로 원자 교체한다 — 병렬 파이프라인의 동시 갱신이 서로를 덮지 않는다.
@Component
public class WorkbenchRunRegistry {

    private final Map<String, WorkbenchRun> runs = new ConcurrentHashMap<>();

    public void put(WorkbenchRun run) {
        runs.put(run.runId(), run);
    }

    public Optional<WorkbenchRun> find(String runId) {
        return Optional.ofNullable(runs.get(runId));
    }

    public WorkbenchRun update(String runId, UnaryOperator<WorkbenchRun> change) {
        WorkbenchRun updated = runs.computeIfPresent(runId, (id, run) -> change.apply(run));
        if (updated == null) {
            throw new IllegalStateException("갱신할 실행이 레지스트리에 없음: " + runId);
        }
        return updated;
    }
}
