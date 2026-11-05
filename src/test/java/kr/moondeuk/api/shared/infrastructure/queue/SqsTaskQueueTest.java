package kr.moondeuk.api.shared.infrastructure.queue;

import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.when;
import software.amazon.awssdk.services.sqs.model.QueueAttributeName;
import software.amazon.awssdk.services.sqs.model.GetQueueAttributesResponse;
import software.amazon.awssdk.services.sqs.model.GetQueueAttributesRequest;
import java.time.Duration;
import java.util.Map;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import kr.moondeuk.api.shared.infrastructure.queue.QueueProperties.Spec;
import kr.moondeuk.api.shared.infrastructure.queue.QueueProperties.Transport;
import software.amazon.awssdk.services.sqs.SqsClient;
import software.amazon.awssdk.services.sqs.model.SendMessageRequest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

class SqsTaskQueueTest {

    private static final String CONCEPT_URL = "https://sqs.ap-northeast-2.amazonaws.com/123/moondeuk-dev-concept";

    private final SqsClient sqsClient = mock(SqsClient.class);

    private SqsTaskQueue queueWith(Map<String, Spec> queues) {
        return new SqsTaskQueue(sqsClient, new QueueProperties(Transport.SQS, 20, queues));
    }

    private static Spec spec(String url) {
        return new Spec(url, 4, Duration.ofSeconds(180), 3);
    }

    @Nested
    class 발행 {

        @Test
        void 큐_논리_이름에_설정된_URL_로_본문을_보낸다() {
            // given
            SqsTaskQueue queue = queueWith(Map.of("concept", spec(CONCEPT_URL)));

            // when
            queue.publish("concept", "{\"chunkId\":\"c1\"}");

            // then
            ArgumentCaptor<SendMessageRequest> request = ArgumentCaptor.forClass(SendMessageRequest.class);
            verify(sqsClient).sendMessage(request.capture());
            assertThat(request.getValue().queueUrl()).isEqualTo(CONCEPT_URL);
            assertThat(request.getValue().messageBody()).isEqualTo("{\"chunkId\":\"c1\"}");
        }

        @Test
        void 설정에_없는_큐로는_보내지_않고_실패한다() {
            // given
            SqsTaskQueue queue = queueWith(Map.of("concept", spec(CONCEPT_URL)));

            // when & then
            assertThatThrownBy(() -> queue.publish("generate", "{}"))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("generate");
            verify(sqsClient, never()).sendMessage(any(SendMessageRequest.class));
        }

        @Test
        void URL_이_비어_있는_큐로는_보내지_않고_실패한다() {
            // given
            SqsTaskQueue queue = queueWith(Map.of("concept", spec(" ")));

            // when & then
            assertThatThrownBy(() -> queue.publish("concept", "{}"))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("concept");
            verify(sqsClient, never()).sendMessage(any(SendMessageRequest.class));
        }
    }

    @Nested
    class 소비자_등록 {

        @Test
        void 등록한_핸들러를_큐_이름으로_돌려준다() {
            // given
            SqsTaskQueue queue = queueWith(Map.of("concept", spec(CONCEPT_URL)));
            TaskHandler handler = envelope -> { };

            // when
            queue.register("concept", handler);

            // then
            assertThat(queue.handlers()).containsExactly(Map.entry("concept", handler));
        }

        @Test
        void 설정에_없는_큐에는_등록할_수_없다() {
            // given
            SqsTaskQueue queue = queueWith(Map.of("concept", spec(CONCEPT_URL)));

            // when & then
            assertThatThrownBy(() -> queue.register("filter", envelope -> { }))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("filter");
        }
    }

    @Nested
    class 적체 {

        @Test
        void 대기와_처리_중_메시지_수를_더해_돌려준다() {
            // given
            SqsTaskQueue queue = queueWith(Map.of("concept", spec(CONCEPT_URL)));
            when(sqsClient.getQueueAttributes(any(GetQueueAttributesRequest.class))).thenReturn(
                    GetQueueAttributesResponse.builder().attributes(Map.of(
                            QueueAttributeName.APPROXIMATE_NUMBER_OF_MESSAGES, "6",
                            QueueAttributeName.APPROXIMATE_NUMBER_OF_MESSAGES_NOT_VISIBLE, "4")).build());

            // when
            long backlog = queue.backlog("concept");

            // then
            assertThat(backlog).isEqualTo(10);
            verify(sqsClient).getQueueAttributes(argThat((GetQueueAttributesRequest request) ->
                    request.queueUrl().equals(CONCEPT_URL)));
        }
    }
}
