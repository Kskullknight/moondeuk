package kr.moondeuk.api.review.generation.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

// 파일 팬아웃 상한(DEV-615) — LLM 리미터와 별개 세마포어. 퍼밋 수를 넘는 파일 작업은 줄을 선다.
class FileFanoutLimiterTest {

    @Nested
    class 동시_실행_상한 {

        @Test
        void 동시_실행_수가_허용치를_넘지_않는다() throws Exception {
            // given — 허용 1, 작업 4개를 가상 스레드로 동시에 던진다
            FileFanoutLimiter limiter = new FileFanoutLimiter(1);
            AtomicInteger inFlight = new AtomicInteger();
            AtomicInteger peak = new AtomicInteger();
            CountDownLatch done = new CountDownLatch(4);
            List<Thread> threads = new ArrayList<>();
            for (int i = 0; i < 4; i++) {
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

            // when
            done.await();

            // then
            assertThat(peak.get()).isEqualTo(1);
        }

        @Test
        void 작업이_예외를_던져도_퍼밋이_반환된다() {
            // given
            FileFanoutLimiter limiter = new FileFanoutLimiter(1);

            // when & then — 예외는 그대로 전파되고
            assertThatThrownBy(() -> limiter.run(() -> {
                throw new IllegalStateException("boom");
            })).isInstanceOf(IllegalStateException.class);

            // then — 다음 작업이 막히지 않는다
            assertThat(limiter.run(() -> "ok")).isEqualTo("ok");
        }
    }

    @Nested
    class 설정_검증 {

        @Test
        void 허용치가_0_이하면_기동_실패한다() {
            // when & then
            assertThatThrownBy(() -> new FileFanoutLimiter(0))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("file-fanout");
        }
    }

    // 운영 관측(DEV-615) — 안별 지연 비용은 "퍼밋을 얼마나 기다렸나"로 읽는다. Prometheus 이름: file_fanout_wait_seconds_*, file_fanout_active, file_fanout_queued
    @Nested
    class 관측_메트릭 {

        @Test
        void 퍼밋_대기_시간을_타이머에_기록하고_진행_중_수를_게이지로_낸다() throws Exception {
            // given — 허용 1. 첫 작업이 퍼밋을 쥔 동안 두 번째 작업이 줄을 선다
            SimpleMeterRegistry registry = new SimpleMeterRegistry();
            FileFanoutLimiter limiter = new FileFanoutLimiter(1, registry);
            CountDownLatch secondQueued = new CountDownLatch(1);
            CountDownLatch release = new CountDownLatch(1);
            Thread first = Thread.ofVirtual().start(() -> limiter.run(() -> {
                try {
                    secondQueued.await();
                    Thread.sleep(50);
                    release.countDown();
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                }
                return null;
            }));
            // 첫 작업이 퍼밋을 쥔 뒤에야 두 번째를 보낸다 — 먼저 보내면 두 번째가 퍼밋을 가져가 줄을 서지 않는다(레이스)
            while (registry.get("file.fanout.active").gauge().value() < 1) {
                Thread.onSpinWait();
            }
            Thread second = Thread.ofVirtual().unstarted(() -> limiter.run(() -> "ok"));

            // when — 두 번째가 줄을 선 순간의 게이지를 읽고, 첫 번째를 풀어 둘 다 끝낸다
            second.start();
            while (registry.get("file.fanout.queued").gauge().value() < 1) {
                Thread.onSpinWait();
            }
            double activeWhileQueued = registry.get("file.fanout.active").gauge().value();
            secondQueued.countDown();
            first.join();
            second.join();

            // then
            assertThat(activeWhileQueued).isEqualTo(1);
            assertThat(registry.get("file.fanout.active").gauge().value()).isZero();
            assertThat(registry.get("file.fanout.queued").gauge().value()).isZero();
            assertThat(registry.get("file.fanout.wait").timer().count()).isEqualTo(2);
            assertThat(registry.get("file.fanout.wait").timer().max(java.util.concurrent.TimeUnit.MILLISECONDS))
                    .isGreaterThanOrEqualTo(50);
        }
    }
}
