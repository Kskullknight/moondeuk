package kr.moondeuk.api.shared.infrastructure.queue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

import org.slf4j.MDC;
import org.springframework.context.SmartLifecycle;

import kr.moondeuk.api.shared.infrastructure.queue.QueueProperties.Spec;
import lombok.extern.slf4j.Slf4j;
import software.amazon.awssdk.services.sqs.SqsClient;
import software.amazon.awssdk.services.sqs.model.ChangeMessageVisibilityRequest;
import software.amazon.awssdk.services.sqs.model.DeleteMessageRequest;
import software.amazon.awssdk.services.sqs.model.Message;
import software.amazon.awssdk.services.sqs.model.MessageSystemAttributeName;
import software.amazon.awssdk.services.sqs.model.ReceiveMessageRequest;

// SQS 소비 루프(DEV-694) — SqsTaskQueue 에 등록된 큐마다 가상 스레드 하나가 롱폴링하고, 받은 메시지는 workers 실행기에서 처리한다.
// - 큐별 동시 처리 상한(Spec.concurrency)은 세마포어로 지킨다. 자리가 있는 만큼만(최대 10) 받아 메모리가 아니라 SQS 에서 기다리게 한다.
// - 핸들러가 정상 반환하면 DeleteMessage(ACK), 던지면 지우지 않는다 → 가시성 만료 뒤 재전달, maxReceive 를 넘기면 인프라 redrive 가 DLQ 로.
// - 처리 중에는 가시성의 절반마다 ChangeMessageVisibility 로 연장한다(LLM 리미터·fanout 대기로 만료돼 중복 처리되는 것을 막는다).
// - MDC 에 큐 이름·메시지 ID 를 두고 끝나면 지운다. workers 는 virtualTaskExecutor(MDC·OTel 전파 데코레이터)를 쓴다.
// - stop 은 새 수신을 멈추고 처리 중인 메시지를 가시성 시간까지 기다린다(롤링 배포 시 중복 처리 줄이기).
@Slf4j
public class SqsPollingRunner implements SmartLifecycle {

    public static final String MDC_QUEUE = "queue";
    public static final String MDC_MESSAGE_ID = "messageId";
    private static final int SQS_MAX_BATCH = 10;

    private final SqsClient sqsClient;
    private final SqsTaskQueue taskQueue;
    private final QueueProperties properties;
    private final Executor workers;
    private final ScheduledExecutorService heartbeats;
    private final Map<String, Semaphore> permits = new ConcurrentHashMap<>();
    private final List<Thread> pollers = new ArrayList<>();
    private volatile boolean running;

    public SqsPollingRunner(SqsClient sqsClient, SqsTaskQueue taskQueue, QueueProperties properties,
                            Executor workers, ScheduledExecutorService heartbeats) {
        this.sqsClient = sqsClient;
        this.taskQueue = taskQueue;
        this.properties = properties;
        this.workers = workers;
        this.heartbeats = heartbeats;
    }

    @Override
    public synchronized void start() {
        running = true;
        for (String queue : taskQueue.handlers().keySet()) {
            pollers.add(Thread.ofVirtual().name("sqs-poll-" + queue).start(() -> pollLoop(queue)));
        }
        log.info("SQS 소비 시작 [queues={}]", taskQueue.handlers().keySet());
    }

    // 컨텍스트 종료 시(빈 destroyMethod) — 러너가 소유한 하트비트 스케줄러를 닫는다
    public void destroy() {
        heartbeats.shutdownNow();
    }

    @Override
    public synchronized void stop() {
        running = false;
        pollers.forEach(Thread::interrupt);
        pollers.clear();
        for (Map.Entry<String, Semaphore> entry : permits.entrySet()) {
            Spec spec = properties.spec(entry.getKey());
            try {
                if (!entry.getValue().tryAcquire(spec.concurrency(), spec.visibility().toMillis(), TimeUnit.MILLISECONDS)) {
                    log.warn("SQS 소비 종료 — 처리 중 메시지를 다 기다리지 못함 [queue={}]", entry.getKey());
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    private void pollLoop(String queue) {
        while (running) {
            try {
                pollOnce(queue);
            } catch (RuntimeException e) {
                if (!running) {
                    return;
                }
                log.warn("SQS 수신 실패 — 잠시 뒤 다시 [queue={}]", queue, e);
                sleepQuietly(1_000);
            }
        }
    }

    // 자리가 하나 날 때까지 기다린 뒤 남은 자리만큼(최대 10) 한 번 받아 처리를 맡긴다. 받은 건수를 돌려준다
    int pollOnce(String queue) {
        Spec spec = properties.spec(queue);
        Semaphore slots = permitsOf(queue, spec);
        try {
            slots.acquire();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return 0;
        }
        int reserved = 1;
        while (reserved < SQS_MAX_BATCH && slots.tryAcquire()) {
            reserved++;
        }
        List<Message> messages;
        try {
            messages = sqsClient.receiveMessage(ReceiveMessageRequest.builder()
                    .queueUrl(taskQueue.urlOf(queue))
                    .maxNumberOfMessages(reserved)
                    .waitTimeSeconds(properties.waitSeconds())
                    .visibilityTimeout((int) spec.visibility().toSeconds())
                    .messageSystemAttributeNames(MessageSystemAttributeName.APPROXIMATE_RECEIVE_COUNT)
                    .build()).messages();
        } catch (RuntimeException e) {
            slots.release(reserved);
            throw e;
        }
        slots.release(reserved - messages.size());
        for (Message message : messages) {
            workers.execute(() -> {
                try {
                    process(queue, spec, message);
                } finally {
                    slots.release();
                }
            });
        }
        return messages.size();
    }

    int availablePermits(String queue) {
        return permitsOf(queue, properties.spec(queue)).availablePermits();
    }

    private void process(String queue, Spec spec, Message message) {
        String url = taskQueue.urlOf(queue);
        long period = spec.visibility().toMillis() / 2;
        ScheduledFuture<?> heartbeat = heartbeats.scheduleAtFixedRate(
                () -> extendVisibility(url, message, spec), period, period, TimeUnit.MILLISECONDS);
        MDC.put(MDC_QUEUE, queue);
        MDC.put(MDC_MESSAGE_ID, message.messageId());
        try {
            TaskHandler handler = taskQueue.handlers().get(queue);
            handler.handle(new TaskEnvelope(queue, message.messageId(), message.body(), receiveCountOf(message)));
            sqsClient.deleteMessage(DeleteMessageRequest.builder()
                    .queueUrl(url)
                    .receiptHandle(message.receiptHandle())
                    .build());
        } catch (RuntimeException e) {
            log.warn("큐 메시지 처리 실패 — 가시성 만료 뒤 재전달 [queue={}, messageId={}]", queue, message.messageId(), e);
        } finally {
            heartbeat.cancel(false);
            MDC.remove(MDC_QUEUE);
            MDC.remove(MDC_MESSAGE_ID);
        }
    }

    private void extendVisibility(String url, Message message, Spec spec) {
        try {
            sqsClient.changeMessageVisibility(ChangeMessageVisibilityRequest.builder()
                    .queueUrl(url)
                    .receiptHandle(message.receiptHandle())
                    .visibilityTimeout((int) spec.visibility().toSeconds())
                    .build());
        } catch (RuntimeException e) {
            log.warn("가시성 연장 실패 [messageId={}]", message.messageId(), e);
        }
    }

    private Semaphore permitsOf(String queue, Spec spec) {
        return permits.computeIfAbsent(queue, q -> new Semaphore(spec.concurrency()));
    }

    private static int receiveCountOf(Message message) {
        String count = message.attributes().get(MessageSystemAttributeName.APPROXIMATE_RECEIVE_COUNT);
        return count == null ? 1 : Integer.parseInt(count);
    }

    private static void sleepQuietly(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
