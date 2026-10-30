package kr.moondeuk.api.review.workbench.application.staged;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.UnaryOperator;

import org.springframework.stereotype.Component;

import kr.moondeuk.api.review.workbench.domain.staged.TrackCompareRun;

// 트랙 비교 실행의 프로세스 로컬 저장소(DEV-630) — StagedRunRegistry 와 같은 패턴. 갱신은 computeIfPresent 로 원자 교체해
// 청크 병렬 실행의 동시 갱신이 서로를 덮지 않는다.
@Component
public class TrackCompareRegistry {

    private final Map<String, TrackCompareRun> runs = new ConcurrentHashMap<>();

    public void put(TrackCompareRun run) {
        runs.put(run.runId(), run);
    }

    public Optional<TrackCompareRun> find(String runId) {
        return Optional.ofNullable(runs.get(runId));
    }

    public List<TrackCompareRun> all() {
        return List.copyOf(runs.values());
    }

    public TrackCompareRun update(String runId, UnaryOperator<TrackCompareRun> change) {
        TrackCompareRun updated = runs.computeIfPresent(runId, (id, run) -> change.apply(run));
        if (updated == null) {
            throw new IllegalStateException("갱신할 비교 실행이 레지스트리에 없음: " + runId);
        }
        return updated;
    }
}
