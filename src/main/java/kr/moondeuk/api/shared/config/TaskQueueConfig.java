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

import kr.moondeuk.api.shared.infrastructure.queue.InMemoryTaskQueue;
import kr.moondeuk.api.shared.infrastructure.queue.QueueProperties;
import kr.moondeuk.api.shared.infrastructure.queue.SqsPollingRunner;
import kr.moondeuk.api.shared.infrastructure.queue.SqsTaskQueue;
import kr.moondeuk.api.shared.infrastructure.queue.TaskQueue;
import software.amazon.awssdk.services.sqs.SqsClient;

// 작업 큐 배선(DEV-694). app.queue.transport=sqs 면 SQS 발행기와 폴링 러너(SmartLifecycle — 기동 시 등록된 큐를 폴링),
// 그 외(기본 memory)면 인메모리 큐 — 로컬은 자동 처리, 테스트는 수동 드레인(app.queue.memory-dispatch).
// 메시지 처리는 virtualTaskExecutor(MDC·OTel 전파). 하트비트는 틱만 쏘는 가상 스레드 스케줄러 하나 — 크기 있는 풀이 아니라
// "커스텀 풀 금지" 원칙의 virtualTaskExecutor 예외와 같은 성격이다.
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

        @Bean(destroyMethod = "shutdownNow")
        public ScheduledExecutorService queueHeartbeatScheduler() {
            return Executors.newSingleThreadScheduledExecutor(Thread.ofVirtual().name("sqs-heartbeat").factory());
        }

        @Bean
        public SqsPollingRunner sqsPollingRunner(SqsClient sqsClient, SqsTaskQueue sqsTaskQueue,
                                                 QueueProperties properties,
                                                 @Qualifier("virtualTaskExecutor") Executor workers,
                                                 ScheduledExecutorService queueHeartbeatScheduler) {
            return new SqsPollingRunner(sqsClient, sqsTaskQueue, properties, workers, queueHeartbeatScheduler);
        }
    }
}
