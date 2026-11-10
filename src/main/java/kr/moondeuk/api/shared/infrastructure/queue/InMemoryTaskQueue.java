package kr.moondeuk.api.shared.infrastructure.queue;

import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executor;

// 인메모리 작업 큐(DEV-694). 두 모드:
//   수동(manual, 테스트) — 발행은 쌓기만 하고, 테스트가 deliverNext/drain 으로 원하는 순서대로 전달한다.
//   자동(autoDispatch, SQS 없는 로컬 실행) — 발행하면 dispatcher 에서 바로 핸들러를 부른다. 실패하면 backoff × 수신 횟수만큼 쉬고
//     다시 부르고, 최대 수신에 닿으면 DLQ 로 옮기며 <큐>-dlq 핸들러가 있으면 그쪽으로 넘긴다(SQS redrive + DLQ 소비와 같은 규칙).
//     핸들러가 아직 없는 큐의 메시지는 쌓아 둔다. 프로세스가 죽으면 메시지는 사라진다 — 로컬 전용(정체 감시가 DB 상태로 다시 낸다).
// SQS 의 성질을 흉내 낸다: 핸들러가 던지면 같은 messageId 로 수신 횟수를 올려 큐 뒤로 되돌리고, 최대 수신 횟수에 닿으면 DLQ 로 옮긴다.
// redeliverLast 는 "처리는 끝났는데 ACK 가 유실된" 중복 전달을 재현한다. 스레드 안전하지만 전달은 호출 스레드에서 동기로 한다.
public final class InMemoryTaskQueue implements TaskQueue {

    public static final int DEFAULT_MAX_RECEIVE = 3;

    private static final String DLQ_SUFFIX = "-dlq";

    private final int maxReceive;
    private final Executor dispatcher;
    private final Duration retryBackoff;
    private final Map<String, TaskHandler> handlers = new HashMap<>();
    private final Map<String, Deque<Message>> pending = new HashMap<>();
    private final Map<String, List<String>> deadLetters = new HashMap<>();
    private final Map<String, Message> lastHandled = new HashMap<>();
    private final Map<String, Integer> published = new HashMap<>();

    private InMemoryTaskQueue(int maxReceive, Executor dispatcher, Duration retryBackoff) {
        this.maxReceive = maxReceive;
        this.dispatcher = dispatcher;
        this.retryBackoff = retryBackoff;
    }

    public static InMemoryTaskQueue manual() {
        return new InMemoryTaskQueue(DEFAULT_MAX_RECEIVE, null, Duration.ZERO);
    }

    public static InMemoryTaskQueue autoDispatch(Executor dispatcher, Duration retryBackoff) {
        return new InMemoryTaskQueue(DEFAULT_MAX_RECEIVE, dispatcher, retryBackoff);
    }

    public boolean autoDispatching() {
        return dispatcher != null;
    }

    @Override
    public void publish(String queue, String body) {
        Message message = new Message(UUID.randomUUID().toString(), body, 0);
        TaskHandler handler;
        synchronized (this) {
            published.merge(queue, 1, Integer::sum);
            handler = dispatcher == null ? null : handlers.get(queue);
            if (handler == null) {
                pending.computeIfAbsent(queue, q -> new ArrayDeque<>()).addLast(message);
                return;
            }
        }
        dispatcher.execute(() -> deliverUntilDone(queue, handler, message));
    }

    // 자동 모드 — 성공하거나 최대 수신에 닿을 때까지 다시 부른다. 닿으면 DLQ 로(소비자가 있으면 그쪽으로 발행)
    private void deliverUntilDone(String queue, TaskHandler handler, Message first) {
        Message message = first;
        while (true) {
            message = message.received();
            try {
                handler.handle(new TaskEnvelope(queue, message.id(), message.body(), message.receiveCount()));
                synchronized (this) {
                    lastHandled.put(queue, message);
                }
                return;
            } catch (RuntimeException e) {
                if (message.receiveCount() >= maxReceive) {
                    synchronized (this) {
                        deadLetters.computeIfAbsent(queue, q -> new ArrayList<>()).add(message.body());
                    }
                    if (!queue.endsWith(DLQ_SUFFIX) && hasHandler(queue + DLQ_SUFFIX)) {
                        publish(queue + DLQ_SUFFIX, message.body());
                    }
                    return;
                }
                sleep(retryBackoff.multipliedBy(message.receiveCount()));
            }
        }
    }

    private synchronized boolean hasHandler(String queue) {
        return handlers.containsKey(queue);
    }

    private static void sleep(Duration duration) {
        if (duration.isZero()) {
            return;
        }
        try {
            Thread.sleep(duration.toMillis());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @Override
    public synchronized void register(String queue, TaskHandler handler) {
        handlers.put(queue, handler);
    }

    // 맨 앞 메시지 하나를 전달한다. 비어 있으면 false. 핸들러 예외는 그대로 던진다(메시지는 되돌리거나 DLQ 로)
    public boolean deliverNext(String queue) {
        TaskHandler handler;
        Message message;
        synchronized (this) {
            handler = handlers.get(queue);
            if (handler == null) {
                throw new IllegalStateException("핸들러가 등록되지 않은 큐: " + queue);
            }
            Deque<Message> messages = pending.get(queue);
            if (messages == null || messages.isEmpty()) {
                return false;
            }
            message = messages.pollFirst().received();
        }
        dispatch(queue, handler, message);
        return true;
    }

    // 큐가 빌 때까지 전달한다 — 처리 중 같은 큐로 새로 발행된 메시지도 포함. 처리한 건수를 돌려준다
    public int drain(String queue) {
        int handled = 0;
        while (deliverNext(queue)) {
            handled++;
        }
        return handled;
    }

    // 마지막으로 정상 처리한 메시지를 같은 messageId·다음 수신 횟수로 한 번 더 전달한다(ACK 유실 재현)
    public void redeliverLast(String queue) {
        TaskHandler handler;
        Message message;
        synchronized (this) {
            handler = handlers.get(queue);
            Message last = lastHandled.get(queue);
            if (handler == null || last == null) {
                throw new IllegalStateException("다시 전달할 메시지가 없는 큐: " + queue);
            }
            message = last.received();
        }
        dispatch(queue, handler, message);
    }

    // 쌓인 메시지·DLQ·처리 기록을 지운다(핸들러는 남긴다) — 공유 테스트 컨텍스트에서 테스트끼리 메시지가 섞이지 않게
    public synchronized void clear() {
        pending.clear();
        deadLetters.clear();
        lastHandled.clear();
        published.clear();
    }

    // 아직 전달하지 않은 메시지 수. 자동 처리 모드는 발행 즉시 가상 스레드로 넘겨 대기열이 없으므로 재시도 대기분만 남는다
    @Override
    public synchronized long backlog(String queue) {
        Deque<Message> messages = pending.get(queue);
        return messages == null ? 0 : messages.size();
    }

    public synchronized List<String> pending(String queue) {
        Deque<Message> messages = pending.get(queue);
        return messages == null ? List.of() : messages.stream().map(Message::body).toList();
    }

    public synchronized List<String> deadLetters(String queue) {
        return List.copyOf(deadLetters.getOrDefault(queue, List.of()));
    }

    public synchronized int published(String queue) {
        return published.getOrDefault(queue, 0);
    }

    private void dispatch(String queue, TaskHandler handler, Message message) {
        try {
            handler.handle(new TaskEnvelope(queue, message.id(), message.body(), message.receiveCount()));
        } catch (RuntimeException | Error e) {
            synchronized (this) {
                if (message.receiveCount() >= maxReceive) {
                    deadLetters.computeIfAbsent(queue, q -> new ArrayList<>()).add(message.body());
                } else {
                    pending.computeIfAbsent(queue, q -> new ArrayDeque<>()).addLast(message);
                }
            }
            throw e;
        }
        synchronized (this) {
            lastHandled.put(queue, message);
        }
    }

    private record Message(String id, String body, int receiveCount) {

        Message received() {
            return new Message(id, body, receiveCount + 1);
        }
    }
}
