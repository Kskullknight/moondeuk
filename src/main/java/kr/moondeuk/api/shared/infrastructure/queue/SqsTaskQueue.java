package kr.moondeuk.api.shared.infrastructure.queue;

import java.util.LinkedHashMap;
import java.util.Map;

import software.amazon.awssdk.services.sqs.SqsClient;
import software.amazon.awssdk.services.sqs.model.GetQueueAttributesRequest;
import software.amazon.awssdk.services.sqs.model.QueueAttributeName;
import software.amazon.awssdk.services.sqs.model.SendMessageRequest;

// 운영 작업 큐(DEV-694) — 발행은 SQS SendMessage, 소비는 SqsPollingRunner 가 이 큐에 등록된 핸들러를 꺼내 폴링한다.
// 큐 논리 이름 → URL 은 QueueProperties. 설정에 없거나 URL 이 빈 큐는 발행·등록 모두 기동/호출 시점에 실패시킨다(조용한 유실 방지).
public class SqsTaskQueue implements TaskQueue {

    private final SqsClient sqsClient;
    private final QueueProperties properties;
    private final Map<String, TaskHandler> handlers = new LinkedHashMap<>();

    public SqsTaskQueue(SqsClient sqsClient, QueueProperties properties) {
        this.sqsClient = sqsClient;
        this.properties = properties;
    }

    @Override
    public void publish(String queue, String body) {
        sqsClient.sendMessage(SendMessageRequest.builder()
                .queueUrl(urlOf(queue))
                .messageBody(body)
                .build());
    }

    @Override
    public synchronized void register(String queue, TaskHandler handler) {
        urlOf(queue);
        handlers.put(queue, handler);
    }

    // 대기(ApproximateNumberOfMessages) + 처리 중(NotVisible). SQS 근사치라 정확한 수가 아니라 "비었는지"를 보는 데 쓴다
    @Override
    public long backlog(String queue) {
        Map<QueueAttributeName, String> attributes = sqsClient.getQueueAttributes(GetQueueAttributesRequest.builder()
                .queueUrl(urlOf(queue))
                .attributeNames(QueueAttributeName.APPROXIMATE_NUMBER_OF_MESSAGES,
                        QueueAttributeName.APPROXIMATE_NUMBER_OF_MESSAGES_NOT_VISIBLE)
                .build()).attributes();
        return count(attributes.get(QueueAttributeName.APPROXIMATE_NUMBER_OF_MESSAGES))
                + count(attributes.get(QueueAttributeName.APPROXIMATE_NUMBER_OF_MESSAGES_NOT_VISIBLE));
    }

    private static long count(String value) {
        return value == null ? 0 : Long.parseLong(value);
    }

    public QueueProperties properties() {
        return properties;
    }

    public synchronized Map<String, TaskHandler> handlers() {
        return Map.copyOf(handlers);
    }

    String urlOf(String queue) {
        String url = properties.spec(queue).url();
        if (url == null || url.isBlank()) {
            throw new IllegalStateException("URL 이 비어 있는 큐: " + queue);
        }
        return url;
    }
}
