package kr.moondeuk.api.review.generation.queue.application;

import java.util.function.Consumer;

import org.slf4j.MDC;

import kr.moondeuk.api.shared.infrastructure.queue.TaskEnvelope;

// 큐 워커 공통 진입(DEV-694) — 메시지를 읽고 처리하는 동안 MDC 에 잡·파일·단위 ID 를 둔다(로그 필드·Sentry 태그).
// 러너가 둔 큐 이름·메시지 ID 는 그대로 두고, 여기서 둔 키만 끝에 지운다.
final class QueueWorkerContext {

    static final String MDC_JOB_ID = "jobId";
    static final String MDC_FILE_ID = "fileId";
    static final String MDC_UNIT_ID = "unitId";

    private QueueWorkerContext() {
    }

    static void run(TaskEnvelope envelope, Consumer<QueueMessage> work) {
        QueueMessage message = QueueMessage.fromJson(envelope.body());
        putIfPresent(MDC_JOB_ID, message.jobId());
        putIfPresent(MDC_FILE_ID, message.fileId());
        putIfPresent(MDC_UNIT_ID, message.unitId());
        try {
            work.accept(message);
        } finally {
            MDC.remove(MDC_JOB_ID);
            MDC.remove(MDC_FILE_ID);
            MDC.remove(MDC_UNIT_ID);
        }
    }

    private static void putIfPresent(String key, String value) {
        if (value != null) {
            MDC.put(key, value);
        }
    }
}
