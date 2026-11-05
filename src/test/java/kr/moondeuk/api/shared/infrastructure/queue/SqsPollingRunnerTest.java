package kr.moondeuk.api.shared.infrastructure.queue;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.slf4j.MDC;

import kr.moondeuk.api.shared.infrastructure.queue.QueueProperties.Spec;
import kr.moondeuk.api.shared.infrastructure.queue.QueueProperties.Transport;
import software.amazon.awssdk.services.sqs.SqsClient;
import software.amazon.awssdk.services.sqs.model.ChangeMessageVisibilityRequest;
import software.amazon.awssdk.services.sqs.model.DeleteMessageRequest;
import software.amazon.awssdk.services.sqs.model.Message;
import software.amazon.awssdk.services.sqs.model.MessageSystemAttributeName;
import software.amazon.awssdk.services.sqs.model.ReceiveMessageRequest;
import software.amazon.awssdk.services.sqs.model.ReceiveMessageResponse;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class SqsPollingRunnerTest {

    private static final String URL = "https://sqs.ap-northeast-2.amazonaws.com/123/moondeuk-dev-concept";
    private static final Duration VISIBILITY = Duration.ofSeconds(180);

    private final SqsClient sqsClient = mock(SqsClient.class);
    private final ScheduledExecutorService heartbeats = mock(ScheduledExecutorService.class);
    private final ScheduledFuture<?> heartbeat = mock(ScheduledFuture.class);
    private final List<Runnable> submitted = new ArrayList<>();
    private SqsTaskQueue queue;

    @BeforeEach
    void setUp() {
        doReturnHeartbeat();
        queue = new SqsTaskQueue(sqsClient, properties(4));
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private void doReturnHeartbeat() {
        when(heartbeats.scheduleAtFixedRate(any(Runnable.class), anyLong(), anyLong(), any(TimeUnit.class)))
                .thenReturn((ScheduledFuture) heartbeat);
    }

    private static QueueProperties properties(int concurrency) {
        return new QueueProperties(Transport.SQS, 20, Map.of("concept", new Spec(URL, concurrency, VISIBILITY, 3)));
    }

    // 작업을 바로 돌리는 실행기 — 처리 결과를 같은 스레드에서 검증한다
    private SqsPollingRunner runnerRunningInline() {
        return new SqsPollingRunner(sqsClient, queue, queue.properties(), Runnable::run, heartbeats);
    }

    // 작업을 쌓기만 하는 실행기 — 처리 중(in-flight) 상태를 붙잡아 둔다
    private SqsPollingRunner runnerHoldingTasks(SqsTaskQueue holdingQueue) {
        return new SqsPollingRunner(sqsClient, holdingQueue, holdingQueue.properties(), submitted::add, heartbeats);
    }

    private void receives(Message... messages) {
        when(sqsClient.receiveMessage(any(ReceiveMessageRequest.class)))
                .thenReturn(ReceiveMessageResponse.builder().messages(messages).build());
    }

    private static Message message(String id, String body, int receiveCount) {
        return Message.builder()
                .messageId(id)
                .receiptHandle("rh-" + id)
                .body(body)
                .attributes(Map.of(MessageSystemAttributeName.APPROXIMATE_RECEIVE_COUNT, String.valueOf(receiveCount)))
                .build();
    }

    @Nested
    class 수신 {

        @Test
        void 큐_URL_로_동시_처리_상한만큼_롱폴링하며_가시성과_수신_횟수_속성을_요청한다() {
            // given
            queue.register("concept", envelope -> { });
            receives();

            // when
            runnerRunningInline().pollOnce("concept");

            // then
            ArgumentCaptor<ReceiveMessageRequest> request = ArgumentCaptor.forClass(ReceiveMessageRequest.class);
            verify(sqsClient).receiveMessage(request.capture());
            assertThat(request.getValue().queueUrl()).isEqualTo(URL);
            assertThat(request.getValue().maxNumberOfMessages()).isEqualTo(4);
            assertThat(request.getValue().waitTimeSeconds()).isEqualTo(20);
            assertThat(request.getValue().visibilityTimeout()).isEqualTo(180);
            assertThat(request.getValue().messageSystemAttributeNames())
                    .contains(MessageSystemAttributeName.APPROXIMATE_RECEIVE_COUNT);
        }

        @Test
        void 받은_메시지를_핸들러에_수신_횟수와_함께_넘긴다() {
            // given
            List<TaskEnvelope> received = new ArrayList<>();
            queue.register("concept", received::add);
            receives(message("m1", "{\"chunkId\":\"c1\"}", 2));

            // when
            int count = runnerRunningInline().pollOnce("concept");

            // then
            assertThat(count).isEqualTo(1);
            assertThat(received).containsExactly(new TaskEnvelope("concept", "m1", "{\"chunkId\":\"c1\"}", 2));
        }
    }

    @Nested
    class ACK {

        @Test
        void 핸들러가_정상_반환하면_메시지를_삭제한다() {
            // given
            queue.register("concept", envelope -> { });
            receives(message("m1", "{}", 1));

            // when
            runnerRunningInline().pollOnce("concept");

            // then
            ArgumentCaptor<DeleteMessageRequest> delete = ArgumentCaptor.forClass(DeleteMessageRequest.class);
            verify(sqsClient).deleteMessage(delete.capture());
            assertThat(delete.getValue().queueUrl()).isEqualTo(URL);
            assertThat(delete.getValue().receiptHandle()).isEqualTo("rh-m1");
        }

        @Test
        void 핸들러가_던지면_삭제하지_않아_가시성_만료_뒤_재전달된다() {
            // given
            queue.register("concept", envelope -> {
                throw new IllegalStateException("일시 오류");
            });
            receives(message("m1", "{}", 1));

            // when
            runnerRunningInline().pollOnce("concept");

            // then
            verify(sqsClient, never()).deleteMessage(any(DeleteMessageRequest.class));
        }
    }

    @Nested
    class 하트비트 {

        @Test
        void 처리_중에는_가시성의_절반마다_가시성을_다시_연장한다() {
            // given
            queue.register("concept", envelope -> { });
            receives(message("m1", "{}", 1));

            // when
            runnerRunningInline().pollOnce("concept");

            // then
            ArgumentCaptor<Runnable> task = ArgumentCaptor.forClass(Runnable.class);
            verify(heartbeats).scheduleAtFixedRate(task.capture(), eq(90_000L), eq(90_000L), eq(TimeUnit.MILLISECONDS));
            task.getValue().run();
            ArgumentCaptor<ChangeMessageVisibilityRequest> change =
                    ArgumentCaptor.forClass(ChangeMessageVisibilityRequest.class);
            verify(sqsClient).changeMessageVisibility(change.capture());
            assertThat(change.getValue().queueUrl()).isEqualTo(URL);
            assertThat(change.getValue().receiptHandle()).isEqualTo("rh-m1");
            assertThat(change.getValue().visibilityTimeout()).isEqualTo(180);
        }

        @Test
        void 처리가_끝나면_성공이든_실패든_하트비트를_멈춘다() {
            // given
            queue.register("concept", envelope -> {
                throw new IllegalStateException("일시 오류");
            });
            receives(message("m1", "{}", 1));

            // when
            runnerRunningInline().pollOnce("concept");

            // then
            verify(heartbeat).cancel(false);
        }
    }

    @Nested
    class 동시_처리_상한 {

        @Test
        void 처리_중인_메시지가_상한을_채우면_남는_자리가_없고_처리가_끝나면_돌려준다() {
            // given
            SqsTaskQueue limited = new SqsTaskQueue(sqsClient, properties(2));
            limited.register("concept", envelope -> { });
            receives(message("m1", "{}", 1), message("m2", "{}", 1));
            SqsPollingRunner runner = runnerHoldingTasks(limited);

            // when
            runner.pollOnce("concept");

            // then
            assertThat(runner.availablePermits("concept")).isZero();
            submitted.forEach(Runnable::run);
            assertThat(runner.availablePermits("concept")).isEqualTo(2);
        }

        @Test
        void 받은_메시지가_요청보다_적으면_남은_자리를_바로_돌려준다() {
            // given
            SqsTaskQueue limited = new SqsTaskQueue(sqsClient, properties(2));
            limited.register("concept", envelope -> { });
            receives(message("m1", "{}", 1));
            SqsPollingRunner runner = runnerHoldingTasks(limited);

            // when
            runner.pollOnce("concept");

            // then
            assertThat(runner.availablePermits("concept")).isEqualTo(1);
        }
    }

    @Nested
    class 로그_문맥 {

        @Test
        void 처리_중에는_MDC_에_큐_이름과_메시지_ID_를_두고_끝나면_지운다() {
            // given
            AtomicReference<String> queueDuring = new AtomicReference<>();
            AtomicReference<String> messageDuring = new AtomicReference<>();
            queue.register("concept", envelope -> {
                queueDuring.set(MDC.get(SqsPollingRunner.MDC_QUEUE));
                messageDuring.set(MDC.get(SqsPollingRunner.MDC_MESSAGE_ID));
            });
            receives(message("m1", "{}", 1));

            // when
            runnerRunningInline().pollOnce("concept");

            // then
            assertThat(queueDuring.get()).isEqualTo("concept");
            assertThat(messageDuring.get()).isEqualTo("m1");
            assertThat(MDC.get(SqsPollingRunner.MDC_QUEUE)).isNull();
            assertThat(MDC.get(SqsPollingRunner.MDC_MESSAGE_ID)).isNull();
        }
    }
}
