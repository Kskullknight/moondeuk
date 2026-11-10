package kr.moondeuk.api.shared.infrastructure.queue;

import java.time.Duration;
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

import io.micrometer.core.instrument.MeterRegistry;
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
// - 핸들러가 정상 반환하면 DeleteMessage(ACK). 던지면 지우지 않고 가시성을 30초×수신 횟수(가시성 상한)로 줄여 곧 재전달되게 한다(DEV-705);
//   maxReceive 를 넘기면 인프라 redrive 가 DLQ 로. UnsupportedTaskException 은 가시성 0 — 이 태스크가 못 다루는 메시지를 다른 태스크에 넘긴다.
//   TransientTaskException(일시 오류)은 가시성을 줄이지 않는다 — 수 분 뒤 재전달.
// - 처리 중에는 가시성의 절반마다 ChangeMessageVisibility 로 연장한다(LLM 리미터·fanout 대기로 만료돼 중복 처리되는 것을 막는다).
//   틱만 heartbeats 스케줄러가 쏘고 실제 SQS 호출은 workers(가상 스레드)에서 한다 — SQS 가 느려도 다른 메시지의 연장이 밀리지 않게.
//   연장 실패는 task.queue.visibility_extend_failed{queue} 로 센다.
// - start 는 startDelay 뒤에 폴링을 시작한다(0 이면 즉시) — 콜드 JIT 중 수십 건을 동시에 받아 헬스체크를 놓치지 않게(prod 는 인프라가 지정).
// - stop 은 새 수신을 멈추고 처리 중인 메시지를 shutdownGrace(모든 큐 합산) 안에서만 기다린다. 예산을 넘긴 메시지와 종료 중 받은 메시지는
//   가시성 0 으로 반납해 새 태스크가 바로 받게 한다(워커는 멱등). ECS stopTimeout·Spring 종료 단계(30초) 안에 끝나야 한다.
// - MDC 에 큐 이름·메시지 ID 를 두고 끝나면 지운다. workers 는 virtualTaskExecutor(MDC·OTel 전파 데코레이터)를 쓴다.
@Slf4j
public class SqsPollingRunner implements SmartLifecycle {

    public static final String MDC_QUEUE = "queue";
    public static final String MDC_MESSAGE_ID = "messageId";
    static final String EXTEND_FAILED_METRIC = "task.queue.visibility_extend_failed";
    private static final int SQS_MAX_BATCH = 10;
    private static final Duration RETRY_BACKOFF = Duration.ofSeconds(30);
    // 가시성 변경(연장·반납·백오프)만 요청별로 짧게 — 클라이언트 전체 타임아웃은 롱폴링(wait-seconds)보다 길어야 해서(SqsConfig)
    private static final Duration VISIBILITY_CALL_TIMEOUT = Duration.ofSeconds(10);
    private static final Duration VISIBILITY_ATTEMPT_TIMEOUT = Duration.ofSeconds(5);

    private final SqsClient sqsClient;
    private final SqsTaskQueue taskQueue;
    private final QueueProperties properties;
    private final Executor workers;
    private final ScheduledExecutorService heartbeats;
    private final MeterRegistry registry;
    private final Duration startDelay;
    private final Duration shutdownGrace;
    private final Map<String, Semaphore> permits = new ConcurrentHashMap<>();
    private final Map<String, InFlight> inFlight = new ConcurrentHashMap<>();
    private final List<Thread> pollers = new ArrayList<>();
    private volatile boolean running;
    private volatile boolean stopping;

    public SqsPollingRunner(SqsClient sqsClient, SqsTaskQueue taskQueue, QueueProperties properties,
                            Executor workers, ScheduledExecutorService heartbeats, MeterRegistry registry,
                            Duration startDelay, Duration shutdownGrace) {
        this.sqsClient = sqsClient;
        this.taskQueue = taskQueue;
        this.properties = properties;
        this.workers = workers;
        this.heartbeats = heartbeats;
        this.registry = registry;
        this.startDelay = startDelay;
        this.shutdownGrace = shutdownGrace;
    }

    @Override
    public synchronized void start() {
        running = true;
        stopping = false;
        if (startDelay.isZero() || startDelay.isNegative()) {
            startPollers();
            return;
        }
        heartbeats.schedule(this::startPollers, startDelay.toMillis(), TimeUnit.MILLISECONDS);
        log.info("SQS 소비는 {} 뒤 시작 [queues={}]", startDelay, taskQueue.handlers().keySet());
    }

    private synchronized void startPollers() {
        if (!running) {
            return;
        }
        for (String queue : taskQueue.handlers().keySet()) {
            pollers.add(Thread.ofVirtual().name("sqs-poll-" + queue).start(() -> pollLoop(queue)));
        }
        log.info("SQS 소비 시작 [queues={}]", taskQueue.handlers().keySet());
    }

    // 폴러가 떠 있는지(시작 지연 중이면 false)
    synchronized boolean polling() {
        return !pollers.isEmpty();
    }

    // 컨텍스트 종료 시(빈 destroyMethod) — stop 이 먼저 돌아 하트비트가 모두 취소된 뒤, 러너가 소유한 스케줄러를 닫는다
    public void destroy() {
        heartbeats.shutdownNow();
    }

    @Override
    public synchronized void stop() {
        running = false;
        stopping = true;
        pollers.forEach(Thread::interrupt);
        pollers.clear();
        long deadline = System.nanoTime() + shutdownGrace.toNanos();
        for (Map.Entry<String, Semaphore> entry : permits.entrySet()) {
            Spec spec = properties.spec(entry.getKey());
            long remaining = Math.max(0, deadline - System.nanoTime());
            try {
                if (!entry.getValue().tryAcquire(spec.concurrency(), remaining, TimeUnit.NANOSECONDS)) {
                    log.warn("SQS 소비 종료 — 예산 {} 안에 처리 중 메시지를 다 기다리지 못함 [queue={}]", shutdownGrace, entry.getKey());
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        releaseInFlight();
    }

    // 예산을 넘겨 아직 처리 중인 메시지를 가시성 0 으로 돌려놓는다 — 새 태스크가 바로 받는다. 이쪽 처리는 JVM 과 함께 끝난다(워커 멱등)
    private void releaseInFlight() {
        List<InFlight> remaining = List.copyOf(inFlight.values());
        for (InFlight flight : remaining) {
            flight.cancelHeartbeat();
            changeVisibility(flight, 0, "종료 반납");
            inFlight.remove(flight.message().receiptHandle());
        }
        if (!remaining.isEmpty()) {
            log.warn("SQS 소비 종료 — 처리 중 메시지 {}건을 가시성 0 으로 반납", remaining.size());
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

    // 자리가 하나 날 때까지 기다린 뒤 남은 자리만큼(최대 10) 한 번 받아 처리를 맡긴다. 처리에 넘긴 건수를 돌려준다.
    // 종료가 시작된 뒤 돌아온 메시지는 처리하지 않고 가시성 0 으로 반납한다(0 건)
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
        String url = taskQueue.urlOf(queue);
        List<Message> messages;
        try {
            messages = sqsClient.receiveMessage(ReceiveMessageRequest.builder()
                    .queueUrl(url)
                    .maxNumberOfMessages(reserved)
                    .waitTimeSeconds(properties.waitSeconds())
                    .visibilityTimeout((int) spec.visibility().toSeconds())
                    .messageSystemAttributeNames(MessageSystemAttributeName.APPROXIMATE_RECEIVE_COUNT)
                    .build()).messages();
        } catch (RuntimeException e) {
            slots.release(reserved);
            throw e;
        }
        if (stopping) {
            slots.release(reserved);
            for (Message message : messages) {
                changeVisibility(new InFlight(queue, url, message), 0, "종료 중 수신 반납");
            }
            return 0;
        }
        slots.release(reserved - messages.size());
        for (Message message : messages) {
            InFlight flight = new InFlight(queue, url, message);
            inFlight.put(message.receiptHandle(), flight);
            workers.execute(() -> {
                try {
                    process(flight, spec);
                } finally {
                    inFlight.remove(message.receiptHandle());
                    slots.release();
                }
            });
        }
        return messages.size();
    }

    int availablePermits(String queue) {
        return permitsOf(queue, properties.spec(queue)).availablePermits();
    }

    InFlight inFlight(String receiptHandle) {
        return inFlight.get(receiptHandle);
    }

    private void process(InFlight flight, Spec spec) {
        Message message = flight.message();
        long period = spec.visibility().toMillis() / 2;
        flight.heartbeat(heartbeats.scheduleAtFixedRate(
                () -> workers.execute(() -> extendVisibility(flight, spec)), period, period, TimeUnit.MILLISECONDS));
        MDC.put(MDC_QUEUE, flight.queue());
        MDC.put(MDC_MESSAGE_ID, message.messageId());
        int receiveCount = receiveCountOf(message);
        try {
            TaskHandler handler = taskQueue.handlers().get(flight.queue());
            handler.handle(new TaskEnvelope(flight.queue(), message.messageId(), message.body(), receiveCount));
        } catch (UnsupportedTaskException e) {
            log.info("큐 메시지를 이 태스크가 처리할 수 없음 — 가시성 0 으로 반납 [queue={}, messageId={}]: {}",
                    flight.queue(), message.messageId(), e.getMessage());
            changeVisibility(flight, 0, "처리 불가 반납");
            return;
        } catch (TransientTaskException e) {
            // 일시 오류(DB·벤더 흔들림) — 백오프로 당기지 않고 큐 가시성(수 분) 그대로 재전달. 짧은 장애에 3회 수신을 다 써서 DLQ 로 가지 않게
            log.warn("큐 메시지 처리 일시 오류 — 가시성 만료 뒤 재전달 [queue={}, messageId={}, receiveCount={}]",
                    flight.queue(), message.messageId(), receiveCount, e);
            return;
        } catch (RuntimeException e) {
            int backoff = retryBackoffSeconds(spec, receiveCount);
            log.warn("큐 메시지 처리 실패 — {}초 뒤 재전달 [queue={}, messageId={}, receiveCount={}]",
                    backoff, flight.queue(), message.messageId(), receiveCount, e);
            changeVisibility(flight, backoff, "실패 백오프");
            return;
        } finally {
            flight.cancelHeartbeat();
            MDC.remove(MDC_QUEUE);
            MDC.remove(MDC_MESSAGE_ID);
        }
        acknowledge(flight);
    }

    private void acknowledge(InFlight flight) {
        try {
            sqsClient.deleteMessage(DeleteMessageRequest.builder()
                    .queueUrl(flight.url())
                    .receiptHandle(flight.message().receiptHandle())
                    .build());
        } catch (RuntimeException e) {
            log.warn("큐 메시지 ACK 실패 — 가시성 만료 뒤 중복 전달될 수 있음(워커 멱등) [queue={}, messageId={}]",
                    flight.queue(), flight.message().messageId(), e);
        }
    }

    // 일시 오류 재시도 간격: 30초 × 수신 횟수, 큐 가시성을 넘지 않는다
    private static int retryBackoffSeconds(Spec spec, int receiveCount) {
        return (int) Math.min(spec.visibility().toSeconds(), RETRY_BACKOFF.toSeconds() * receiveCount);
    }

    private void extendVisibility(InFlight flight, Spec spec) {
        if (!changeVisibility(flight, (int) spec.visibility().toSeconds(), "연장")) {
            registry.counter(EXTEND_FAILED_METRIC, "queue", flight.queue()).increment();
        }
    }

    private boolean changeVisibility(InFlight flight, int seconds, String reason) {
        try {
            sqsClient.changeMessageVisibility(ChangeMessageVisibilityRequest.builder()
                    .queueUrl(flight.url())
                    .receiptHandle(flight.message().receiptHandle())
                    .visibilityTimeout(seconds)
                    .overrideConfiguration(config -> config
                            .apiCallTimeout(VISIBILITY_CALL_TIMEOUT)
                            .apiCallAttemptTimeout(VISIBILITY_ATTEMPT_TIMEOUT))
                    .build());
            return true;
        } catch (RuntimeException e) {
            log.warn("가시성 변경 실패 [{}, queue={}, messageId={}, seconds={}]", reason, flight.queue(),
                    flight.message().messageId(), seconds, e);
            return false;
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

    // 처리 중(받아서 ACK·반납 전) 메시지 하나 — 종료 때 반납하고 하트비트를 멈추려면 러너가 들고 있어야 한다
    static final class InFlight {

        private final String queue;
        private final String url;
        private final Message message;
        private volatile ScheduledFuture<?> heartbeat;

        InFlight(String queue, String url, Message message) {
            this.queue = queue;
            this.url = url;
            this.message = message;
        }

        String queue() {
            return queue;
        }

        String url() {
            return url;
        }

        Message message() {
            return message;
        }

        void heartbeat(ScheduledFuture<?> heartbeat) {
            this.heartbeat = heartbeat;
        }

        void cancelHeartbeat() {
            ScheduledFuture<?> current = heartbeat;
            if (current != null) {
                current.cancel(false);
            }
        }
    }
}
