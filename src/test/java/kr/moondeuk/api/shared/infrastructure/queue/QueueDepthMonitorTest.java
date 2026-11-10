package kr.moondeuk.api.shared.infrastructure.queue;

import java.time.Duration;
import java.util.Map;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import software.amazon.awssdk.services.sqs.SqsClient;
import software.amazon.awssdk.services.sqs.model.GetQueueAttributesRequest;
import software.amazon.awssdk.services.sqs.model.GetQueueAttributesResponse;
import software.amazon.awssdk.services.sqs.model.QueueAttributeName;
import software.amazon.awssdk.services.sqs.model.SqsException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

// 큐 깊이 측정(DEV-695) — SQS 에 대기·처리 중 메시지 수를 물어 게이지로 보인다. DLQ 는 인프라 명명 규칙(<큐 URL>-dlq)으로 찾는다.
// 모든 서버가 같은 큐를 보므로 대시보드·알림은 이 지표를 max 로 합친다.
class QueueDepthMonitorTest {

    private static final String CONCEPT_URL = "https://sqs.ap-northeast-2.amazonaws.com/1/moondeuk-dev-gen-concept";
    private static final String DLQ_URL = "https://sqs.ap-northeast-2.amazonaws.com/1/moondeuk-dev-gen-transcribe-window-dlq";

    private final SqsClient sqs = mock(SqsClient.class);
    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final QueueProperties properties = new QueueProperties(QueueProperties.Transport.SQS, 20, Map.of(
            "concept", new QueueProperties.Spec(CONCEPT_URL, 4, Duration.ofSeconds(180), 3),
            "transcribe-window-dlq", new QueueProperties.Spec(DLQ_URL, 1, Duration.ofSeconds(60), 3),
            "filter", new QueueProperties.Spec("", 4, Duration.ofSeconds(300), 3)));

    private static GetQueueAttributesResponse depth(int visible, int inFlight) {
        return GetQueueAttributesResponse.builder().attributes(Map.of(
                QueueAttributeName.APPROXIMATE_NUMBER_OF_MESSAGES, String.valueOf(visible),
                QueueAttributeName.APPROXIMATE_NUMBER_OF_MESSAGES_NOT_VISIBLE, String.valueOf(inFlight))).build();
    }

    private double gauge(String queue, boolean dlq, String state) {
        return registry.get("task.queue.depth").tags("queue", queue, "dlq", String.valueOf(dlq), "state", state)
                .gauge().value();
    }

    @Nested
    class 측정 {

        @Test
        void 큐와_그_DLQ_의_대기_처리_중_수를_게이지로_보인다() {
            // given
            when(sqs.getQueueAttributes(any(GetQueueAttributesRequest.class))).thenAnswer(invocation -> {
                GetQueueAttributesRequest request = invocation.getArgument(0);
                return request.queueUrl().equals(CONCEPT_URL) ? depth(7, 2) : depth(1, 0);
            });
            QueueDepthMonitor monitor = new QueueDepthMonitor(sqs, properties, registry);

            // when
            monitor.refresh();

            // then
            assertThat(gauge("concept", false, "visible")).isEqualTo(7);
            assertThat(gauge("concept", false, "in_flight")).isEqualTo(2);
            assertThat(gauge("concept", true, "visible")).isEqualTo(1);
            assertThat(gauge("concept", true, "in_flight")).isZero();
        }

        @Test
        void URL_없는_큐와_DLQ_소비용으로_등록된_큐는_따로_재지_않는다() {
            // given
            when(sqs.getQueueAttributes(any(GetQueueAttributesRequest.class))).thenReturn(depth(0, 0));

            // when
            new QueueDepthMonitor(sqs, properties, registry).refresh();

            // then
            assertThat(registry.find("task.queue.depth").tag("queue", "filter").gauges()).isEmpty();
            assertThat(registry.find("task.queue.depth").tag("queue", "transcribe-window-dlq").gauges()).isEmpty();
            assertThat(registry.find("task.queue.depth").gauges()).hasSize(4);
        }

        @Test
        void 조회에_실패한_큐는_마지막_값을_유지하고_다른_큐는_계속_잰다() {
            // given
            when(sqs.getQueueAttributes(any(GetQueueAttributesRequest.class))).thenReturn(depth(3, 1));
            QueueDepthMonitor monitor = new QueueDepthMonitor(sqs, properties, registry);
            monitor.refresh();
            when(sqs.getQueueAttributes(any(GetQueueAttributesRequest.class))).thenAnswer(invocation -> {
                GetQueueAttributesRequest request = invocation.getArgument(0);
                if (request.queueUrl().equals(CONCEPT_URL)) {
                    throw SqsException.builder().message("throttled").build();
                }
                return depth(5, 0);
            });

            // when
            monitor.refresh();

            // then
            assertThat(gauge("concept", false, "visible")).isEqualTo(3);
            assertThat(gauge("concept", true, "visible")).isEqualTo(5);
        }
    }
}
