package kr.moondeuk.api.review.generation.queue.application;

import java.time.Duration;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

// 생성 큐 지표(DEV-695) — 이름·태그를 한곳에 모아 대시보드·알림 쿼리가 의존하는 계약을 고정한다.
class QueueMetricsTest {

    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final QueueMetrics metrics = new QueueMetrics(registry);

    @Nested
    class 메시지_처리 {

        @Test
        void 처리_결과를_큐와_결과별_타이머로_남기고_두_번째_수신부터_재전달로_센다() {
            // given
            TaskHandlerStub ok = new TaskHandlerStub(false);
            TaskHandlerStub boom = new TaskHandlerStub(true);

            // when
            metrics.handle("concept", 1, ok);
            assertThatThrownBy(() -> metrics.handle("concept", 2, boom)).isInstanceOf(IllegalStateException.class);

            // then
            assertThat(registry.get("quiz.generation.queue.handle").tags("queue", "concept", "outcome", "ack")
                    .timer().count()).isEqualTo(1);
            assertThat(registry.get("quiz.generation.queue.handle").tags("queue", "concept", "outcome", "error")
                    .timer().count()).isEqualTo(1);
            assertThat(registry.get("quiz.generation.queue.redelivered").tag("queue", "concept").counter().count())
                    .isEqualTo(1);
        }

        @Test
        void 처리_중인_메시지_수를_큐별_게이지로_보이고_끝나면_되돌린다() {
            // given
            double[] during = new double[1];
            Runnable work = () -> during[0] = registry.get("quiz.generation.queue.inflight").tag("queue", "filter")
                    .gauge().value();

            // when
            metrics.handle("filter", 1, work);

            // then
            assertThat(during[0]).isEqualTo(1);
            assertThat(registry.get("quiz.generation.queue.inflight").tag("queue", "filter").gauge().value()).isZero();
        }
    }

    @Nested
    class 단위_상태 {

        @Test
        void 정체_재발행과_포기와_단위_실패를_단계별로_센다() {
            // when
            metrics.republished("window");
            metrics.republished("window");
            metrics.stuck("batch");
            metrics.unitFailed("chunk");

            // then
            assertThat(registry.get("quiz.generation.queue.republished").tag("stage", "window").counter().count())
                    .isEqualTo(2);
            assertThat(registry.get("quiz.generation.queue.stuck").tag("stage", "batch").counter().count()).isEqualTo(1);
            assertThat(registry.get("quiz.generation.queue.unit_failed").tag("stage", "chunk").counter().count())
                    .isEqualTo(1);
        }

        @Test
        void 실패_단위를_품고_성공한_잡을_센다() {
            // when
            metrics.jobPartial();

            // then
            assertThat(registry.get("quiz.generation.queue.job_partial").counter().count()).isEqualTo(1);
        }

        @Test
        void 활성_잡_수는_마지막으로_센_값을_게이지로_보인다() {
            // when
            metrics.activeJobs(3);
            metrics.activeJobs(2);

            // then
            assertThat(registry.get("quiz.generation.queue.jobs.active").gauge().value()).isEqualTo(2);
        }

        @Test
        void 첫_문항까지_걸린_시간을_타이머로_남긴다() {
            // when
            metrics.firstQuiz(Duration.ofSeconds(75));

            // then
            assertThat(registry.get("quiz.generation.first_quiz").timer().totalTime(TimeUnit.SECONDS)).isEqualTo(75);
        }
    }

    private record TaskHandlerStub(boolean fail) implements Runnable {
        @Override
        public void run() {
            if (fail) {
                throw new IllegalStateException("실패");
            }
        }
    }
}
