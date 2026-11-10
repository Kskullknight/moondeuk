package kr.moondeuk.api.shared.infrastructure.queue;

import java.time.Duration;
import java.util.Map;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

// 작업 큐 설정(DEV-694). transport 가 memory 면 InMemoryTaskQueue(테스트·로컬), sqs 면 SQS 와 폴링 러너를 올린다.
// queues 는 큐 논리 이름 → 스펙. DLQ 도 소비자가 있으면 같은 방식으로 이름을 붙여 둔다(예: transcribe-window-dlq).
//   url        SQS 큐 URL(인프라가 환경변수로 주입)
//   concurrency 동시에 처리하는 메시지 수 상한(큐별 in-flight). LLM 동시성은 별도로 전역 리미터가 막는다
//   visibility 가시성 타임아웃 — 러너가 이 값의 절반마다 연장(하트비트)한다. 인프라 큐 설정과 같게 둔다
//   maxReceive 인프라 redrive maxReceiveCount 와 같게 — 워커가 마지막 시도를 알아보는 데 쓴다(QueueFailures). application.properties 가
//              큐마다 QUEUE_MAX_RECEIVE 로 명시한다(DEV-705) — 인프라 값을 바꾸면 이 값도 함께 바꾼다
@ConfigurationProperties(prefix = "app.queue")
public record QueueProperties(
        @DefaultValue("memory") Transport transport,
        @DefaultValue("20") int waitSeconds,
        Map<String, Spec> queues) {

    public enum Transport { MEMORY, SQS }

    public QueueProperties {
        queues = queues == null ? Map.of() : Map.copyOf(queues);
    }

    public Spec spec(String queue) {
        Spec spec = queues.get(queue);
        if (spec == null) {
            throw new IllegalStateException("설정되지 않은 큐: " + queue);
        }
        return spec;
    }

    public record Spec(
            String url,
            @DefaultValue("4") int concurrency,
            @DefaultValue("300s") Duration visibility,
            @DefaultValue("3") int maxReceive) {
    }
}
