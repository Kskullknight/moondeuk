package kr.moondeuk.api.review.generation.infrastructure.ai;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class BedrockConcurrencyLimiterTest {

    @Test
    void 동시_실행_수가_허용치를_넘지_않는다() throws Exception {
        // given — 허용 2, 작업 6개를 동시에 던진다
        BedrockConcurrencyLimiter limiter = new BedrockConcurrencyLimiter(2);
        AtomicInteger inFlight = new AtomicInteger();
        AtomicInteger peak = new AtomicInteger();
        CountDownLatch done = new CountDownLatch(6);
        List<Thread> threads = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            Thread t = Thread.ofVirtual().unstarted(() -> {
                limiter.run(() -> {
                    int now = inFlight.incrementAndGet();
                    peak.accumulateAndGet(now, Math::max);
                    try {
                        Thread.sleep(30);
                    } catch (InterruptedException ignored) {
                        Thread.currentThread().interrupt();
                    }
                    inFlight.decrementAndGet();
                    return null;
                });
                done.countDown();
            });
            threads.add(t);
            t.start();
        }
        done.await();

        // then
        assertThat(peak.get()).isLessThanOrEqualTo(2);
    }

    @Test
    void 작업이_예외를_던져도_허용치가_반환된다() {
        // given
        BedrockConcurrencyLimiter limiter = new BedrockConcurrencyLimiter(1);

        // when
        assertThatThrownBy(() -> limiter.run(() -> {
            throw new IllegalStateException("boom");
        })).isInstanceOf(IllegalStateException.class);

        // then — 다음 작업이 막히지 않는다
        assertThat(limiter.run(() -> "ok")).isEqualTo("ok");
    }

    @Test
    void 허용치가_0_이하면_예외다() {
        assertThatThrownBy(() -> new BedrockConcurrencyLimiter(0)).isInstanceOf(IllegalArgumentException.class);
    }
}
