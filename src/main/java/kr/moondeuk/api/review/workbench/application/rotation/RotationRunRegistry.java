package kr.moondeuk.api.review.workbench.application.rotation;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.UnaryOperator;

import org.springframework.stereotype.Component;

import kr.moondeuk.api.review.workbench.domain.rotation.RotationRun;

// 회전 판정 실행의 프로세스 로컬 저장소 — StagedRunRegistry 와 같은 패턴. 병렬 판정이 끝날 때마다 computeIfPresent 로 원자 교체한다
@Component
public class RotationRunRegistry {

    private final Map<String, RotationRun> runs = new ConcurrentHashMap<>();

    public void put(RotationRun run) {
        runs.put(run.runId(), run);
    }

    public Optional<RotationRun> find(String runId) {
        return Optional.ofNullable(runs.get(runId));
    }

    public RotationRun update(String runId, UnaryOperator<RotationRun> change) {
        RotationRun updated = runs.computeIfPresent(runId, (id, run) -> change.apply(run));
        if (updated == null) {
            throw new IllegalStateException("갱신할 실행이 레지스트리에 없음: " + runId);
        }
        return updated;
    }
}
