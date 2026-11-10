package kr.moondeuk.api.shared.config;

import java.util.concurrent.ScheduledExecutorService;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import kr.moondeuk.api.shared.infrastructure.queue.QueueDepthMonitor;
import java.net.URI;
import java.time.Duration;
import java.util.concurrent.Executor;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.boot.convert.ApplicationConversionService;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.core.task.SyncTaskExecutor;

import kr.moondeuk.api.shared.infrastructure.queue.InMemoryTaskQueue;
import kr.moondeuk.api.shared.infrastructure.queue.QueueProperties;
import kr.moondeuk.api.shared.infrastructure.queue.SqsPollingRunner;
import kr.moondeuk.api.shared.infrastructure.queue.SqsTaskQueue;
import kr.moondeuk.api.shared.infrastructure.queue.TaskQueue;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.sqs.SqsClient;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 작업 큐 배선(DEV-694) — app.queue.transport 에 따라 인메모리 큐 또는 SQS 발행기·폴링 러너가 뜨는지,
 * 큐 스펙이 Duration 까지 바인딩되는지, SqsClient 가 리전·엔드포인트 오버라이드를 따르는지.
 */
class TaskQueueConfigTest {

    final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withInitializer(ctx -> ctx.getBeanFactory().setConversionService(ApplicationConversionService.getSharedInstance()))
            .withBean("virtualTaskExecutor", Executor.class, SyncTaskExecutor::new)
            .withBean(MeterRegistry.class, SimpleMeterRegistry::new)
            .withUserConfiguration(SqsConfig.class, TaskQueueConfig.class)
            .withPropertyValues("app.sqs.region=ap-northeast-2");

    @Nested
    class 기본값 {

        @Test
        void transport_가_없으면_자동_처리_인메모리_큐만_뜨고_SQS_빈은_뜨지_않는다() {
            runner.run(ctx -> {
                assertThat(ctx).hasSingleBean(TaskQueue.class);
                assertThat(ctx.getBean(TaskQueue.class)).isInstanceOf(InMemoryTaskQueue.class);
                assertThat(ctx).doesNotHaveBean(SqsClient.class);
                assertThat(ctx).doesNotHaveBean(SqsPollingRunner.class);
                assertThat(ctx).doesNotHaveBean(QueueDepthMonitor.class);
                assertThat(((InMemoryTaskQueue) ctx.getBean(TaskQueue.class)).autoDispatching()).isTrue();
            });
        }

        @Test
        void 테스트는_인메모리_큐를_수동_드레인으로_둔다() {
            runner.withPropertyValues("app.queue.memory-dispatch=manual")
                    .run(ctx -> assertThat(((InMemoryTaskQueue) ctx.getBean(TaskQueue.class)).autoDispatching())
                            .isFalse());
        }
    }

    @Nested
    class SQS {

        @Test
        void transport_가_sqs_면_SQS_발행기와_폴링_러너가_뜨고_큐_스펙이_바인딩된다() {
            runner.withPropertyValues(
                            "app.queue.transport=sqs",
                            "app.queue.wait-seconds=10",
                            "app.queue.queues.concept.url=https://sqs.ap-northeast-2.amazonaws.com/123/moondeuk-dev-concept",
                            "app.queue.queues.concept.concurrency=4",
                            "app.queue.queues.concept.visibility=180s",
                            "app.queue.queues.concept.max-receive=3")
                    .run(ctx -> {
                        assertThat(ctx.getBean(TaskQueue.class)).isInstanceOf(SqsTaskQueue.class);
                        assertThat(ctx).hasSingleBean(SqsPollingRunner.class);
                        assertThat(ctx).hasSingleBean(QueueDepthMonitor.class);
                        // 하트비트 스케줄러를 빈으로 노출하면 @Scheduled 전부(정체 감시·깊이 측정 등)가 그 1스레드에서 돌고,
                        // Boot 기본 TaskScheduler 도 만들어지지 않는다 — 하트비트가 밀려 가시성이 만료된다 (DEV-695)
                        assertThat(ctx).doesNotHaveBean(ScheduledExecutorService.class);
                        QueueProperties properties = ctx.getBean(QueueProperties.class);
                        assertThat(properties.waitSeconds()).isEqualTo(10);
                        QueueProperties.Spec concept = properties.spec("concept");
                        assertThat(concept.url()).endsWith("moondeuk-dev-concept");
                        assertThat(concept.concurrency()).isEqualTo(4);
                        assertThat(concept.visibility()).isEqualTo(Duration.ofSeconds(180));
                        assertThat(concept.maxReceive()).isEqualTo(3);
                    });
        }

        @Test
        void 스펙의_생략한_값은_기본값으로_채운다() {
            runner.withPropertyValues(
                            "app.queue.transport=sqs",
                            "app.queue.queues.filter.url=https://sqs.ap-northeast-2.amazonaws.com/123/moondeuk-dev-filter")
                    .run(ctx -> {
                        QueueProperties.Spec filter = ctx.getBean(QueueProperties.class).spec("filter");
                        assertThat(filter.concurrency()).isEqualTo(4);
                        assertThat(filter.visibility()).isEqualTo(Duration.ofSeconds(300));
                        assertThat(filter.maxReceive()).isEqualTo(3);
                    });
        }

        @Test
        void SqsClient_는_설정한_리전을_쓰고_엔드포인트_오버라이드가_비어_있으면_두지_않는다() {
            runner.withPropertyValues("app.queue.transport=sqs", "app.sqs.endpoint-override=")
                    .run(ctx -> {
                        SqsClient client = ctx.getBean(SqsClient.class);
                        assertThat(client.serviceClientConfiguration().region()).isEqualTo(Region.AP_NORTHEAST_2);
                        assertThat(client.serviceClientConfiguration().endpointOverride()).isEmpty();
                    });
        }

        @Test
        void SqsClient_는_호출_타임아웃을_롱폴링보다_길게_둔다() {
            // given — DEV-705: 매달린 호출이 하트비트·반납을 막지 않게. 단 ReceiveMessage 롱폴링(wait-seconds, 기본 20초)은 걸리지 않아야 한다
            runner.withPropertyValues("app.queue.transport=sqs")
                    .run(ctx -> {
                        // when
                        var override = ctx.getBean(SqsClient.class).serviceClientConfiguration().overrideConfiguration();

                        // then
                        assertThat(override.apiCallTimeout()).contains(Duration.ofSeconds(30));
                        assertThat(override.apiCallAttemptTimeout()).contains(Duration.ofSeconds(25));
                    });
        }

        @Test
        void 엔드포인트_오버라이드를_주면_그_주소로_보낸다() {
            runner.withPropertyValues("app.queue.transport=sqs", "app.sqs.endpoint-override=http://localhost:9324")
                    .run(ctx -> assertThat(ctx.getBean(SqsClient.class).serviceClientConfiguration().endpointOverride())
                            .contains(URI.create("http://localhost:9324")));
        }
    }
}
