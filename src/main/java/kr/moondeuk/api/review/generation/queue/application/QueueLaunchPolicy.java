package kr.moondeuk.api.review.generation.queue.application;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import kr.moondeuk.api.review.generation.application.GenerationRouter;

// 큐 경로 선택(DEV-694) — app.review.generation.queue.enabled 가 켜져 있고 생성 파이프라인이 staged 일 때만 큐 워커로 돈다.
// 큐 경로는 단계 파이프라인(STAGED)만 나눴으므로 v4·cluster 는 플래그와 무관하게 기존 @Async 경로다. 되돌릴 때는 플래그만 끈다 —
// 이미 큐로 시작한 잡은 워커·정체 감시가 끝까지 처리한다.
@Component
public class QueueLaunchPolicy {

    private final boolean enabled;
    private final GenerationRouter router;

    public QueueLaunchPolicy(@Value("${app.review.generation.queue.enabled:false}") boolean enabled,
                             GenerationRouter router) {
        this.enabled = enabled;
        this.router = router;
    }

    public boolean useQueue() {
        return enabled && router.usesStagedPipeline();
    }
}
