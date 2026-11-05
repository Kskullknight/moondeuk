package kr.moondeuk.api.shared.infrastructure.queue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

import org.springframework.scheduling.annotation.Scheduled;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.extern.slf4j.Slf4j;
import software.amazon.awssdk.services.sqs.SqsClient;
import software.amazon.awssdk.services.sqs.model.GetQueueAttributesRequest;
import software.amazon.awssdk.services.sqs.model.QueueAttributeName;

// 큐 깊이 측정(DEV-695) — 주기마다 SQS 에 대기(visible)·처리 중(in_flight) 메시지 수를 물어 게이지 task.queue.depth{queue, dlq, state}로 보인다.
// DLQ 는 인프라 명명 규칙(<큐 URL>-dlq, moondeuk-infra modules/queues)으로 찾는다 — URL 환경변수를 늘리지 않으려고.
// DLQ 를 소비하려고 따로 등록한 큐(<이름>-dlq)는 본 큐의 DLQ 로 이미 재므로 건너뛴다. URL 이 비어 있으면(그 큐를 안 쓰는 환경) 재지 않는다.
// 모든 서버가 같은 큐를 보고하므로 대시보드·알림은 sum 이 아니라 max 로 합친다. 조회가 실패하면 그 큐는 마지막 값을 유지한다.
// 권한: sqs:GetQueueAttributes(앱 태스크 롤 SqsAppQueues 에 이미 있음, gen-* 라 DLQ 포함).
@Slf4j
public class QueueDepthMonitor {

    static final String DLQ_SUFFIX = "-dlq";
    private static final List<QueueAttributeName> ATTRIBUTES = List.of(
            QueueAttributeName.APPROXIMATE_NUMBER_OF_MESSAGES,
            QueueAttributeName.APPROXIMATE_NUMBER_OF_MESSAGES_NOT_VISIBLE);

    private final SqsClient sqs;
    private final List<Target> targets = new ArrayList<>();

    public QueueDepthMonitor(SqsClient sqs, QueueProperties properties, MeterRegistry registry) {
        this.sqs = sqs;
        for (Map.Entry<String, QueueProperties.Spec> entry : properties.queues().entrySet()) {
            String queue = entry.getKey();
            String url = entry.getValue().url();
            if (queue.endsWith(DLQ_SUFFIX) || url == null || url.isBlank()) {
                continue;
            }
            targets.add(Target.register(registry, queue, false, url));
            targets.add(Target.register(registry, queue, true, url + DLQ_SUFFIX));
        }
    }

    @Scheduled(fixedDelayString = "${app.queue.depth-interval:PT30S}")
    public void refresh() {
        for (Target target : targets) {
            try {
                Map<QueueAttributeName, String> attributes = sqs.getQueueAttributes(GetQueueAttributesRequest.builder()
                        .queueUrl(target.url()).attributeNames(ATTRIBUTES).build()).attributes();
                target.visible().set(parse(attributes.get(QueueAttributeName.APPROXIMATE_NUMBER_OF_MESSAGES)));
                target.inFlight().set(parse(attributes.get(QueueAttributeName.APPROXIMATE_NUMBER_OF_MESSAGES_NOT_VISIBLE)));
            } catch (RuntimeException e) {
                log.warn("큐 깊이 조회 실패 — 마지막 값 유지 [queue={}, dlq={}]: {}", target.queue(), target.dlq(),
                        e.getMessage());
            }
        }
    }

    private static long parse(String value) {
        return value == null ? 0 : Long.parseLong(value);
    }

    private record Target(String queue, boolean dlq, String url, AtomicLong visible, AtomicLong inFlight) {

        static Target register(MeterRegistry registry, String queue, boolean dlq, String url) {
            Target target = new Target(queue, dlq, url, new AtomicLong(), new AtomicLong());
            gauge(registry, queue, dlq, "visible", target.visible());
            gauge(registry, queue, dlq, "in_flight", target.inFlight());
            return target;
        }

        private static void gauge(MeterRegistry registry, String queue, boolean dlq, String state, AtomicLong value) {
            Gauge.builder("task.queue.depth", value, AtomicLong::get)
                    .description("SQS 대략 메시지 수 — 서버마다 같은 값이라 max 로 합친다")
                    .tags("queue", queue, "dlq", String.valueOf(dlq), "state", state)
                    .register(registry);
        }
    }
}
