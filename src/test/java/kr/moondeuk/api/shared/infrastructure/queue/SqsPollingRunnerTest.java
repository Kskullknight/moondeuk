package kr.moondeuk.api.shared.infrastructure.queue;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executor;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.slf4j.MDC;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import kr.moondeuk.api.shared.infrastructure.queue.QueueProperties.Spec;
import kr.moondeuk.api.shared.infrastructure.queue.QueueProperties.Transport;
import software.amazon.awssdk.services.sqs.SqsClient;
import software.amazon.awssdk.services.sqs.model.ChangeMessageVisibilityRequest;
import software.amazon.awssdk.services.sqs.model.DeleteMessageRequest;
import software.amazon.awssdk.services.sqs.model.Message;
import software.amazon.awssdk.services.sqs.model.MessageSystemAttributeName;
import software.amazon.awssdk.services.sqs.model.ReceiveMessageRequest;
import software.amazon.awssdk.services.sqs.model.ReceiveMessageResponse;
import software.amazon.awssdk.services.sqs.model.SqsException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class SqsPollingRunnerTest {

    private static final String URL = "https://sqs.ap-northeast-2.amazonaws.com/123/moondeuk-dev-concept";
    private static final Duration VISIBILITY = Duration.ofSeconds(180);
    private static final Duration NO_DELAY = Duration.ZERO;
    private static final Duration GRACE = Duration.ofMillis(100);

    private final SqsClient sqsClient = mock(SqsClient.class);
    private final ScheduledExecutorService heartbeats = mock(ScheduledExecutorService.class);
    private final ScheduledFuture<?> heartbeat = mock(ScheduledFuture.class);
    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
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

    private SqsPollingRunner runner(SqsTaskQueue taskQueue, Executor workers, Duration startDelay, Duration grace) {
        return new SqsPollingRunner(sqsClient, taskQueue, taskQueue.properties(), workers, heartbeats, registry,
                startDelay, grace);
    }

    // 작업을 바로 돌리는 실행기 — 처리 결과를 같은 스레드에서 검증한다
    private SqsPollingRunner runnerRunningInline() {
        return runner(queue, Runnable::run, NO_DELAY, GRACE);
    }

    // 작업을 쌓기만 하는 실행기 — 처리 중(in-flight) 상태를 붙잡아 둔다
    private SqsPollingRunner runnerHoldingTasks(SqsTaskQueue holdingQueue) {
        return runner(holdingQueue, submitted::add, NO_DELAY, GRACE);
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

    private List<ChangeMessageVisibilityRequest> visibilityChanges(int expected) {
        ArgumentCaptor<ChangeMessageVisibilityRequest> change =
                ArgumentCaptor.forClass(ChangeMessageVisibilityRequest.class);
        verify(sqsClient, times(expected)).changeMessageVisibility(change.capture());
        return change.getAllValues();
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
        void 핸들러가_던지면_삭제하지_않고_가시성을_30초_곱_수신_횟수로_줄여_빨리_재전달되게_한다() {
            // given — DEV-705: 일시 오류 재시도가 가시성(수 분)이 아니라 수십 초 뒤에
            queue.register("concept", envelope -> {
                throw new IllegalStateException("일시 오류");
            });
            receives(message("m1", "{}", 2));

            // when
            runnerRunningInline().pollOnce("concept");

            // then
            verify(sqsClient, never()).deleteMessage(any(DeleteMessageRequest.class));
            ChangeMessageVisibilityRequest change = visibilityChanges(1).getFirst();
            assertThat(change.queueUrl()).isEqualTo(URL);
            assertThat(change.receiptHandle()).isEqualTo("rh-m1");
            assertThat(change.visibilityTimeout()).isEqualTo(60);
        }

        @Test
        void 실패_백오프는_큐_가시성을_넘지_않는다() {
            // given
            queue.register("concept", envelope -> {
                throw new IllegalStateException("일시 오류");
            });
            receives(message("m1", "{}", 10));

            // when
            runnerRunningInline().pollOnce("concept");

            // then
            assertThat(visibilityChanges(1).getFirst().visibilityTimeout()).isEqualTo(180);
        }

        @Test
        void 핸들러가_처리할_수_없다고_하면_삭제하지_않고_가시성_0_으로_바로_반납한다() {
            // given — DEV-705: 모르는 메시지 버전은 이 태스크가 아니라 새 태스크가 받아야 한다
            queue.register("concept", envelope -> {
                throw new UnsupportedTaskException("메시지 버전 2 는 처리할 수 없음");
            });
            receives(message("m1", "{}", 1));

            // when
            runnerRunningInline().pollOnce("concept");

            // then
            verify(sqsClient, never()).deleteMessage(any(DeleteMessageRequest.class));
            ChangeMessageVisibilityRequest change = visibilityChanges(1).getFirst();
            assertThat(change.receiptHandle()).isEqualTo("rh-m1");
            assertThat(change.visibilityTimeout()).isZero();
        }

        @Test
        void 핸들러가_일시_오류라고_하면_삭제도_백오프도_없이_큐_가시성_그대로_재전달되게_둔다() {
            // given — DEV-705: 벤더 429·DB 커넥션 오류를 30초 간격으로 세 번 쳐서 DLQ 로 보내지 않는다
            queue.register("concept", envelope -> {
                throw new TransientTaskException("rate_limit", new IllegalStateException("429"));
            });
            receives(message("m1", "{}", 2));

            // when
            runnerRunningInline().pollOnce("concept");

            // then
            verify(sqsClient, never()).deleteMessage(any(DeleteMessageRequest.class));
            verify(sqsClient, never()).changeMessageVisibility(any(ChangeMessageVisibilityRequest.class));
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
            ChangeMessageVisibilityRequest change = visibilityChanges(1).getFirst();
            assertThat(change.queueUrl()).isEqualTo(URL);
            assertThat(change.receiptHandle()).isEqualTo("rh-m1");
            assertThat(change.visibilityTimeout()).isEqualTo(180);
        }

        @Test
        void 연장_호출은_짧은_SDK_타임아웃을_요청별로_건다() {
            // given — DEV-705: SQS 가 느려도 연장 하나가 오래 매달리지 않게
            queue.register("concept", envelope -> { });
            receives(message("m1", "{}", 1));

            // when
            runnerRunningInline().pollOnce("concept");
            ArgumentCaptor<Runnable> task = ArgumentCaptor.forClass(Runnable.class);
            verify(heartbeats).scheduleAtFixedRate(task.capture(), anyLong(), anyLong(), any(TimeUnit.class));
            task.getValue().run();

            // then
            ChangeMessageVisibilityRequest change = visibilityChanges(1).getFirst();
            assertThat(change.overrideConfiguration()).hasValueSatisfying(config -> {
                assertThat(config.apiCallTimeout()).contains(Duration.ofSeconds(10));
                assertThat(config.apiCallAttemptTimeout()).contains(Duration.ofSeconds(5));
            });
        }

        @Test
        void 틱은_스케줄러_스레드가_아니라_워커_실행기에서_SQS_를_부른다() {
            // given — DEV-705: 단일 스레드 스케줄러가 느린 호출에 막혀 다른 메시지 연장이 밀리지 않게
            SqsTaskQueue holding = new SqsTaskQueue(sqsClient, properties(4));
            holding.register("concept", envelope -> { });
            receives(message("m1", "{}", 1));
            SqsPollingRunner runner = runnerHoldingTasks(holding);
            runner.pollOnce("concept");
            submitted.removeFirst().run();
            ArgumentCaptor<Runnable> tick = ArgumentCaptor.forClass(Runnable.class);
            verify(heartbeats).scheduleAtFixedRate(tick.capture(), anyLong(), anyLong(), any(TimeUnit.class));

            // when
            tick.getValue().run();

            // then
            verify(sqsClient, never()).changeMessageVisibility(any(ChangeMessageVisibilityRequest.class));
            assertThat(submitted).hasSize(1);
            submitted.removeFirst().run();
            assertThat(visibilityChanges(1).getFirst().receiptHandle()).isEqualTo("rh-m1");
        }

        @Test
        void 연장이_실패하면_큐별_카운터를_올린다() {
            // given
            queue.register("concept", envelope -> { });
            receives(message("m1", "{}", 1));
            when(sqsClient.changeMessageVisibility(any(ChangeMessageVisibilityRequest.class)))
                    .thenThrow(SqsException.builder().message("timeout").build());
            runnerRunningInline().pollOnce("concept");
            ArgumentCaptor<Runnable> task = ArgumentCaptor.forClass(Runnable.class);
            verify(heartbeats).scheduleAtFixedRate(task.capture(), anyLong(), anyLong(), any(TimeUnit.class));

            // when
            task.getValue().run();

            // then
            assertThat(registry.get("task.queue.visibility_extend_failed").tag("queue", "concept").counter().count())
                    .isEqualTo(1);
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
    class 시작 {

        // 롱폴링 흉내 — 비어 있는 응답을 잠시 뒤에 돌려준다(폴러가 바쁘게 돌지 않게)
        private void longPollsEmpty() {
            when(sqsClient.receiveMessage(any(ReceiveMessageRequest.class))).thenAnswer(invocation -> {
                try {
                    Thread.sleep(200);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                return ReceiveMessageResponse.builder().build();
            });
        }

        @Test
        void 시작_지연이_0_이면_start_즉시_큐마다_폴러를_띄운다() {
            // given
            queue.register("concept", envelope -> { });
            longPollsEmpty();
            SqsPollingRunner runner = runner(queue, Runnable::run, NO_DELAY, GRACE);

            // when
            runner.start();

            // then
            try {
                assertThat(runner.isRunning()).isTrue();
                assertThat(runner.polling()).isTrue();
                verify(heartbeats, never()).schedule(any(Runnable.class), anyLong(), any(TimeUnit.class));
            } finally {
                runner.stop();
            }
        }

        @Test
        void 시작_지연이_있으면_그만큼_뒤에_폴링을_시작하도록_예약하고_그동안은_받지_않는다() {
            // given — DEV-705: 콜드 JIT 중 32건 동시 수신으로 헬스체크를 놓치지 않게
            queue.register("concept", envelope -> { });
            SqsPollingRunner runner = runner(queue, Runnable::run, Duration.ofSeconds(45), GRACE);

            // when
            runner.start();

            // then
            try {
                assertThat(runner.isRunning()).isTrue();
                assertThat(runner.polling()).isFalse();
                verify(heartbeats).schedule(any(Runnable.class), eq(45_000L), eq(TimeUnit.MILLISECONDS));
                verify(sqsClient, never()).receiveMessage(any(ReceiveMessageRequest.class));
            } finally {
                runner.stop();
            }
        }
    }

    @Nested
    class 종료 {

        @Test
        void 예산_안에_처리_중_메시지가_끝나지_않으면_가시성_0_으로_반납해_새_태스크가_바로_받게_한다() {
            // given — DEV-705: 블루/그린마다 처리 중 단위가 가시성(최대 600초)만큼 멈추던 것
            SqsTaskQueue limited = new SqsTaskQueue(sqsClient, properties(2));
            limited.register("concept", envelope -> { });
            receives(message("m1", "{}", 1), message("m2", "{}", 1));
            SqsPollingRunner runner = runnerHoldingTasks(limited);
            runner.pollOnce("concept");

            // when
            long started = System.nanoTime();
            runner.stop();

            // then
            assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(5));
            assertThat(visibilityChanges(2))
                    .allSatisfy(change -> {
                        assertThat(change.queueUrl()).isEqualTo(URL);
                        assertThat(change.visibilityTimeout()).isZero();
                    })
                    .extracting(ChangeMessageVisibilityRequest::receiptHandle)
                    .containsExactlyInAnyOrder("rh-m1", "rh-m2");
            verify(sqsClient, never()).deleteMessage(any(DeleteMessageRequest.class));
        }

        @Test
        void 처리_중_메시지가_없으면_반납_호출_없이_바로_끝난다() {
            // given
            queue.register("concept", envelope -> { });
            receives(message("m1", "{}", 1));
            SqsPollingRunner runner = runnerRunningInline();
            runner.pollOnce("concept");

            // when
            runner.stop();

            // then
            verify(sqsClient, never()).changeMessageVisibility(any(ChangeMessageVisibilityRequest.class));
            verify(sqsClient).deleteMessage(any(DeleteMessageRequest.class));
        }

        @Test
        void 종료가_시작된_뒤_롱폴링이_돌려준_메시지는_처리하지_않고_가시성_0_으로_반납한다() {
            // given — dev 실관측: 종료 중 받은 메시지가 옛 태스크와 함께 죽어 600초 뒤에야 재전달됐다
            List<TaskEnvelope> received = new ArrayList<>();
            queue.register("concept", received::add);
            receives(message("m1", "{}", 1));
            SqsPollingRunner runner = runnerRunningInline();
            runner.stop();

            // when
            int count = runner.pollOnce("concept");

            // then
            assertThat(count).isZero();
            assertThat(received).isEmpty();
            verify(sqsClient, never()).deleteMessage(any(DeleteMessageRequest.class));
            ChangeMessageVisibilityRequest change = visibilityChanges(1).getFirst();
            assertThat(change.receiptHandle()).isEqualTo("rh-m1");
            assertThat(change.visibilityTimeout()).isZero();
            assertThat(runner.availablePermits("concept")).isEqualTo(4);
        }

        @Test
        void 반납한_메시지의_하트비트는_멈춘다() {
            // given
            SqsTaskQueue limited = new SqsTaskQueue(sqsClient, properties(1));
            limited.register("concept", envelope -> { });
            receives(message("m1", "{}", 1));
            SqsPollingRunner runner = runnerHoldingTasks(limited);
            runner.pollOnce("concept");
            // 처리 본체는 다른 스레드에서 시작됐다고 치고(하트비트 예약까지), 핸들러는 끝나지 않는다
            SqsPollingRunner.InFlight inFlight = runner.inFlight("rh-m1");
            inFlight.heartbeat(heartbeat);

            // when
            runner.stop();

            // then
            verify(heartbeat).cancel(false);
            assertThat(visibilityChanges(1).getFirst().visibilityTimeout()).isZero();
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
