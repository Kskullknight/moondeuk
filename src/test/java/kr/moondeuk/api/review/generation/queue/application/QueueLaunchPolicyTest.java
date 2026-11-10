package kr.moondeuk.api.review.generation.queue.application;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

import kr.moondeuk.api.review.generation.application.GenerationRouter;

// 큐 경로 선택(DEV-694) — 플래그가 켜져 있고 생성 파이프라인이 staged 일 때만 큐 워커로 돈다. v4·cluster 는 기존 @Async 경로.
class QueueLaunchPolicyTest {

    @Test
    void 플래그가_켜졌고_staged_일_때만_큐_경로다() {
        assertThat(new QueueLaunchPolicy(true, new GenerationRouter("staged", true)).useQueue()).isTrue();
        assertThat(new QueueLaunchPolicy(true, new GenerationRouter("v4", true)).useQueue()).isFalse();
        assertThat(new QueueLaunchPolicy(true, new GenerationRouter("cluster", true)).useQueue()).isFalse();
        assertThat(new QueueLaunchPolicy(false, new GenerationRouter("staged", true)).useQueue()).isFalse();
    }
}
