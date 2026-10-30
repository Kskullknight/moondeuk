package kr.moondeuk.api.review.workbench.application.staged;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.UnaryOperator;

import org.springframework.stereotype.Component;

import kr.moondeuk.api.review.workbench.domain.staged.StagedRun;

// 단계 파이프라인 실행의 프로세스 로컬 저장소 — WorkbenchRunRegistry 와 같은 패턴, 타입만 다르다(기존 레지스트리와 섞지 않는다).
// 레코드는 불변이라 갱신은 computeIfPresent 로 원자 교체 — 청크 병렬 실행의 동시 갱신이 서로를 덮지 않는다.
@Component
public class StagedRunRegistry {

    private final Map<String, StagedRun> runs = new ConcurrentHashMap<>();

    public void put(StagedRun run) {
        runs.put(run.runId(), run);
    }

    public Optional<StagedRun> find(String runId) {
        return Optional.ofNullable(runs.get(runId));
    }

    public StagedRun update(String runId, UnaryOperator<StagedRun> change) {
        StagedRun updated = runs.computeIfPresent(runId, (id, run) -> change.apply(run));
        if (updated == null) {
            throw new IllegalStateException("갱신할 실행이 레지스트리에 없음: " + runId);
        }
        return updated;
    }
}
