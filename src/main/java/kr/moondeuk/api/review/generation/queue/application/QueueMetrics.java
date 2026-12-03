package kr.moondeuk.api.review.generation.queue.application;

import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

import org.springframework.stereotype.Component;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;

// 생성 큐 지표(DEV-695) — 이름·태그를 한곳에 둔다. 대시보드(moondeuk-infra ops/dashboards/generation-queue.json)와
// 알림(ops/push-alerts.sh)이 이 이름에 의존한다. 서버(태스크)마다 따로 세는 값이라 쿼리에서 sum 으로 합친다 —
// 큐 깊이(task.queue.depth)는 모든 서버가 같은 큐를 보므로 max 로 합친다(QueueDepthMonitor).
//   handle       메시지 하나 처리 시간 {queue, outcome=ack|error}
//   redelivered  두 번째 이후 수신 {queue} — 재시도·가시성 만료
//   inflight     지금 처리 중인 메시지 수 {queue}
//   republished  정체 감시가 다시 낸 단위 {stage}, stuck 은 끝내 실패로 흘린 단위
//   unit_failed  실패로 기록된 단위 {stage=window|chunk|batch|file}
//   jobs.active  RUNNING 큐 잡 수(정체 감시가 1분마다 센다)
//   job_partial  성공했지만 실패 단위(창·청크·묶음)가 있던 잡 — 문항이 빠진 문제집(DEV-705)
//   first_quiz   잡 시작 → 첫 문항 공개
//   release_wait 단위가 큐에 선 때 → 워커가 처음 꺼낸 때 {queue} — 번갈아 내보내는 단계(FairReleaser)
@Component
public class QueueMetrics {

    private final MeterRegistry registry;
    private final Map<String, AtomicInteger> inflight = new ConcurrentHashMap<>();
    private final AtomicInteger activeJobs = new AtomicInteger();
    private final Timer firstQuiz;

    public QueueMetrics(MeterRegistry registry) {
        this.registry = registry;
        Gauge.builder("quiz.generation.queue.jobs.active", activeJobs, AtomicInteger::get)
                .description("RUNNING 상태의 큐 경로 잡 수")
                .register(registry);
        this.firstQuiz = Timer.builder("quiz.generation.first_quiz")
                .description("큐 잡 시작부터 첫 문항 공개까지")
                .serviceLevelObjectives(Duration.ofSeconds(30), Duration.ofSeconds(60), Duration.ofSeconds(120),
                        Duration.ofSeconds(180), Duration.ofSeconds(300), Duration.ofSeconds(600), Duration.ofSeconds(1800))
                .register(registry);
    }

    public void handle(String queue, int receiveCount, Runnable work) {
        if (receiveCount > 1) {
            Counter.builder("quiz.generation.queue.redelivered").tag("queue", queue).register(registry).increment();
        }
        AtomicInteger running = inflight.computeIfAbsent(queue, name -> {
            AtomicInteger value = new AtomicInteger();
            Gauge.builder("quiz.generation.queue.inflight", value, AtomicInteger::get).tag("queue", name)
                    .register(registry);
            return value;
        });
        running.incrementAndGet();
        long start = System.nanoTime();
        String outcome = "error";
        try {
            work.run();
            outcome = "ack";
        } finally {
            running.decrementAndGet();
            Timer.builder("quiz.generation.queue.handle").tags("queue", queue, "outcome", outcome)
                    .publishPercentileHistogram()
                    .register(registry)
                    .record(Duration.ofNanos(System.nanoTime() - start));
        }
    }

    public void republished(String stage) {
        registry.counter("quiz.generation.queue.republished", "stage", stage).increment();
    }

    public void stuck(String stage) {
        registry.counter("quiz.generation.queue.stuck", "stage", stage).increment();
    }

    public void unitFailed(String stage) {
        registry.counter("quiz.generation.queue.unit_failed", "stage", stage).increment();
    }

    // 성공으로 끝났지만 실패로 흘린 단위(창·청크·묶음)가 있던 잡 — 문항이 빠진 문제집(DEV-705)
    public void jobPartial() {
        registry.counter("quiz.generation.queue.job_partial").increment();
    }

    public void activeJobs(int count) {
        activeJobs.set(count);
    }

    public void firstQuiz(Duration elapsed) {
        firstQuiz.record(elapsed);
    }

    public void releaseWait(String queue, Duration waited) {
        Timer.builder("quiz.generation.queue.release_wait").tag("queue", queue)
                .description("단위가 큐에 선 때부터 워커가 처음 꺼낼 때까지")
                .serviceLevelObjectives(Duration.ofSeconds(5), Duration.ofSeconds(30), Duration.ofSeconds(60),
                        Duration.ofSeconds(120), Duration.ofSeconds(300), Duration.ofSeconds(600))
                .register(registry)
                .record(waited);
    }
}
