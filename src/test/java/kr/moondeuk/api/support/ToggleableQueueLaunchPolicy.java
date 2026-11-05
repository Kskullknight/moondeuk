package kr.moondeuk.api.support;

import kr.moondeuk.api.review.generation.application.GenerationRouter;
import kr.moondeuk.api.review.generation.queue.application.QueueLaunchPolicy;

// 큐 경로 켜기/끄기(DEV-694) — 프로퍼티로 켜면 테스트 컨텍스트가 하나 더 뜨므로, 공용 컨텍스트에서 테스트가 직접 켜고 끈다.
// 기본은 꺼짐(기존 @Async 경로) — 켠 테스트는 끝에 반드시 끈다.
public class ToggleableQueueLaunchPolicy extends QueueLaunchPolicy {

    private volatile boolean enabled;

    public ToggleableQueueLaunchPolicy(GenerationRouter router) {
        super(false, router);
    }

    public void enable() {
        enabled = true;
    }

    public void disable() {
        enabled = false;
    }

    @Override
    public boolean useQueue() {
        return enabled;
    }
}
