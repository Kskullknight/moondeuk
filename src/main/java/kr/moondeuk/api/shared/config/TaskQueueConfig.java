package kr.moondeuk.api.shared.config;

import java.time.Duration;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import io.micrometer.core.instrument.MeterRegistry;
import kr.moondeuk.api.shared.infrastructure.queue.InMemoryTaskQueue;
import kr.moondeuk.api.shared.infrastructure.queue.QueueDepthMonitor;
import kr.moondeuk.api.shared.infrastructure.queue.QueueProperties;
import kr.moondeuk.api.shared.infrastructure.queue.SqsPollingRunner;
import kr.moondeuk.api.shared.infrastructure.queue.SqsTaskQueue;
import kr.moondeuk.api.shared.infrastructure.queue.TaskQueue;
import software.amazon.awssdk.services.sqs.SqsClient;

// 작업 큐 배선(DEV-694). app.queue.transport=sqs 면 SQS 발행기와 폴링 러너(SmartLifecycle — 기동 시 등록된 큐를 폴링),
// 그 외(기본 memory)면 인메모리 큐 — 로컬은 자동 처리, 테스트는 수동 드레인(app.queue.memory-dispatch).
// 메시지 처리는 virtualTaskExecutor(MDC·OTel 전파). 하트비트는 틱만 쏘는 가상 스레드 스케줄러 하나(실제 SQS 호출은 러너가 workers 로 넘긴다) —
// 크기 있는 풀이 아니라 "커스텀 풀 금지" 원칙의 virtualTaskExecutor 예외와 같은 성격이다. 러너 전용이라 빈으로 내놓지 않는다.
// 시작 지연(app.queue.start-delay)·종료 예산(app.queue.shutdown-grace)은 DEV-705 — 콜드 스타트 폭주·배포 시 처리 중 메시지 반납.
@Configuration
@EnableConfigurationProperties(QueueProperties.class)
public class TaskQueueConfig {

    // SQS 없는 로컬 실행은 자동 처리(발행 즉시 가상 스레드에서 핸들러), 테스트는 수동 드레인(app.queue.memory-dispatch=manual)
    @Bean
    @ConditionalOnProperty(name = "app.queue.transport", havingValue = "memory", matchIfMissing = true)
    public TaskQueue inMemoryTaskQueue(@Value("${app.queue.memory-dispatch:auto}") String dispatch,
                                       @Qualifier("virtualTaskExecutor") Executor workers) {
        if ("manual".equalsIgnoreCase(dispatch)) {
            return InMemoryTaskQueue.manual();
        }
        return InMemoryTaskQueue.autoDispatch(workers, Duration.ofSeconds(1));
    }

    @Configuration
    @ConditionalOnProperty(name = "app.queue.transport", havingValue = "sqs")
    static class Sqs {

        @Bean
        public SqsTaskQueue sqsTaskQueue(SqsClient sqsClient, QueueProperties properties) {
            return new SqsTaskQueue(sqsClient, properties);
        }

        // 하트비트 스케줄러는 빈으로 노출하지 않는다(DEV-695) — ScheduledExecutorService 빈이 있으면 Spring 이 그것을 모든 @Scheduled 의
        // 기본 스케줄러로 쓰고(정체 감시·깊이 측정이 하트비트와 1스레드를 나눠 쓴다), Boot 기본 TaskScheduler 도 만들지 않는다.
        // 러너가 소유하고 컨텍스트 종료 시 destroy 로 닫는다.
        @Bean(destroyMethod = "destroy")
        public SqsPollingRunner sqsPollingRunner(SqsClient sqsClient, SqsTaskQueue sqsTaskQueue,
                                                 QueueProperties properties,
                                                 @Qualifier("virtualTaskExecutor") Executor workers,
                                                 MeterRegistry meterRegistry,
                                                 @Value("${app.queue.start-delay:PT0S}") Duration startDelay,
                                                 @Value("${app.queue.shutdown-grace:PT20S}") Duration shutdownGrace) {
            ScheduledExecutorService heartbeats =
                    Executors.newSingleThreadScheduledExecutor(Thread.ofVirtual().name("sqs-heartbeat").factory());
            return new SqsPollingRunner(sqsClient, sqsTaskQueue, properties, workers, heartbeats, meterRegistry,
                    startDelay, shutdownGrace);
        }

        // 큐·DLQ 깊이 게이지(DEV-695) — 인메모리 큐는 재지 않는다(로컬·테스트)
        @Bean
        public QueueDepthMonitor queueDepthMonitor(SqsClient sqsClient, QueueProperties properties,
                                                   MeterRegistry meterRegistry) {
            return new QueueDepthMonitor(sqsClient, properties, meterRegistry);
        }
    }
}
