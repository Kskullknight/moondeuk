package kr.moondeuk.api.review.generation.queue.application;

import java.util.function.Consumer;

import org.springframework.stereotype.Component;

import jakarta.annotation.PostConstruct;
import kr.moondeuk.api.shared.infrastructure.queue.TaskEnvelope;
import kr.moondeuk.api.shared.infrastructure.queue.TaskHandler;
import kr.moondeuk.api.shared.infrastructure.queue.TaskQueue;
import kr.moondeuk.api.shared.infrastructure.queue.UnsupportedTaskException;

// 생성 파이프라인 큐 등록(DEV-694) — 워커 핸들러를 큐 이름에 등록한다(SQS 러너는 기동 후 등록된 큐만 폴링). 메시지 하나를 처리하고 나면
// 성공·실패와 무관하게 그 잡의 진행률을 DB 카운터로 다시 계산한다 — 워커마다 진행률 호출을 흩어 두지 않으려고 여기 모았다.
// 처리 시간·결과·재전달·in-flight 지표(DEV-695)도 같은 이유로 여기서 감싼다 — SQS·인메모리 모두 이 지점을 지난다.
// 파일 단위 Langfuse 트레이스(QueueFileTrace, DEV-703)도 여기서 연다 — 워커 6개가 각자 열지 않고, 한 파일의 단계들이 한 트레이스로 모인다.
// 메시지는 여기서 한 번 읽는다(DEV-705) — 읽을 수 없으면 그 예외가 그대로 올라가고, 이 태스크보다 큰 version 이면 워커를 부르지 않고
// UnsupportedTaskException 으로 러너가 ACK 없이 반납하게 한다(배포 구간의 신 태스크 메시지).
@Component
public class GenerationQueueRegistrar {

    private final TaskQueue taskQueue;
    private final PrepareFileWorker prepareFile;
    private final TranscribeWindowWorker transcribeWindow;
    private final ChunkInputWorker chunkInput;
    private final ConceptWorker concept;
    private final GenerateWorker generate;
    private final FilterWorker filter;
    private final QueueProgress progress;
    private final QueueMetrics metrics;
    private final QueueFileTrace fileTrace;

    public GenerationQueueRegistrar(TaskQueue taskQueue, PrepareFileWorker prepareFile,
                                    TranscribeWindowWorker transcribeWindow, ChunkInputWorker chunkInput,
                                    ConceptWorker concept, GenerateWorker generate, FilterWorker filter,
                                    QueueProgress progress, QueueMetrics metrics, QueueFileTrace fileTrace) {
        this.taskQueue = taskQueue;
        this.prepareFile = prepareFile;
        this.transcribeWindow = transcribeWindow;
        this.chunkInput = chunkInput;
        this.concept = concept;
        this.generate = generate;
        this.filter = filter;
        this.progress = progress;
        this.metrics = metrics;
        this.fileTrace = fileTrace;
    }

    @PostConstruct
    public void register() {
        taskQueue.register(GenerationQueues.PREPARE_FILE, instrumented(GenerationQueues.PREPARE_FILE, prepareFile::handle));
        taskQueue.register(GenerationQueues.TRANSCRIBE_WINDOW, instrumented(GenerationQueues.TRANSCRIBE_WINDOW, transcribeWindow::handle));
        taskQueue.register(GenerationQueues.TRANSCRIBE_WINDOW_DLQ, instrumented(GenerationQueues.TRANSCRIBE_WINDOW_DLQ, transcribeWindow::handleDeadLetter));
        taskQueue.register(GenerationQueues.CHUNK_INPUT, instrumented(GenerationQueues.CHUNK_INPUT, chunkInput::handle));
        taskQueue.register(GenerationQueues.CONCEPT, instrumented(GenerationQueues.CONCEPT, concept::handle));
        taskQueue.register(GenerationQueues.GENERATE, instrumented(GenerationQueues.GENERATE, generate::handle));
        taskQueue.register(GenerationQueues.FILTER, instrumented(GenerationQueues.FILTER, filter::handle));
    }

    // 메시지 읽기·버전 확인 → 단계 스팬(트레이스) → 지표 → 워커. 진행률 보고는 워커의 성공·실패와 무관하게 마지막에
    private TaskHandler instrumented(String queue, Consumer<TaskEnvelope> handler) {
        return envelope -> {
            QueueMessage message = QueueMessage.fromJson(envelope.body());
            if (!message.supported()) {
                throw new UnsupportedTaskException("큐 메시지 version " + message.version() + " 은 이 태스크(version "
                        + QueueMessage.VERSION + ")가 처리할 수 없음 — 새 태스크에 넘긴다 [queue=" + queue + "]");
            }
            try {
                fileTrace.inFileTrace(queue, envelope,
                        () -> metrics.handle(envelope.queue(), envelope.receiveCount(), () -> handler.accept(envelope)));
            } finally {
                progress.report(message.jobId());
            }
        };
    }
}
