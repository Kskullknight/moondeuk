package kr.moondeuk.api.review.generation.infrastructure.ai;

import java.util.concurrent.CountDownLatch;

import org.junit.jupiter.api.Test;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

import static org.assertj.core.api.Assertions.assertThat;

// LLM·임베딩 리미터 자리 사용 지표(DEV-695) — 큐별 동시 처리 상한 때문에 자리가 노는지, 자리가 모자라 줄이 서는지 본다.
class ConcurrencyLimiterMetricsTest {

    private double gauge(SimpleMeterRegistry registry, String name, String limiter) {
        return registry.get(name).tag("limiter", limiter).gauge().value();
    }

    @Test
    void 리미터마다_최대_자리_사용_중_대기_수를_보인다() throws Exception {
        // given
        LlmConcurrencyLimiter llm = new LlmConcurrencyLimiter(1);
        EmbeddingConcurrencyLimiter embedding = new EmbeddingConcurrencyLimiter(8);
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        new ConcurrencyLimiterMetrics(llm, embedding, registry);
        CountDownLatch holding = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        Thread holder = Thread.ofVirtual().start(() -> llm.run(() -> {
            holding.countDown();
            try {
                release.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return null;
        }));
        holding.await();
        Thread waiter = Thread.ofVirtual().start(() -> llm.run(() -> null));
        while (llm.waiting() == 0) {
            Thread.onSpinWait();
        }

        // when
        double inUse = gauge(registry, "llm.limiter.in_use", "llm");
        double waiting = gauge(registry, "llm.limiter.waiting", "llm");

        // then
        assertThat(inUse).isEqualTo(1);
        assertThat(waiting).isEqualTo(1);
        assertThat(gauge(registry, "llm.limiter.max", "llm")).isEqualTo(1);
        assertThat(gauge(registry, "llm.limiter.max", "embedding")).isEqualTo(8);
        assertThat(gauge(registry, "llm.limiter.in_use", "embedding")).isZero();
        release.countDown();
        holder.join();
        waiter.join();
        assertThat(gauge(registry, "llm.limiter.in_use", "llm")).isZero();
    }
}
