package kr.moondeuk.api.review.generation.queue.application;

import java.util.function.Consumer;

import org.springframework.stereotype.Component;

import jakarta.annotation.PostConstruct;
import kr.moondeuk.api.shared.infrastructure.queue.TaskEnvelope;
import kr.moondeuk.api.shared.infrastructure.queue.TaskHandler;
import kr.moondeuk.api.shared.infrastructure.queue.TaskQueue;

// 생성 파이프라인 큐 등록(DEV-694) — 워커 핸들러를 큐 이름에 등록한다(SQS 러너는 기동 후 등록된 큐만 폴링). 메시지 하나를 처리하고 나면
// 성공·실패와 무관하게 그 잡의 진행률을 DB 카운터로 다시 계산한다 — 워커마다 진행률 호출을 흩어 두지 않으려고 여기 모았다.
// 처리 시간·결과·재전달·in-flight 지표(DEV-695)도 같은 이유로 여기서 감싼다 — SQS·인메모리 모두 이 지점을 지난다.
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

    public GenerationQueueRegistrar(TaskQueue taskQueue, PrepareFileWorker prepareFile,
                                    TranscribeWindowWorker transcribeWindow, ChunkInputWorker chunkInput,
                                    ConceptWorker concept, GenerateWorker generate, FilterWorker filter,
                                    QueueProgress progress, QueueMetrics metrics) {
        this.taskQueue = taskQueue;
        this.prepareFile = prepareFile;
        this.transcribeWindow = transcribeWindow;
        this.chunkInput = chunkInput;
        this.concept = concept;
        this.generate = generate;
        this.filter = filter;
        this.progress = progress;
        this.metrics = metrics;
    }

    @PostConstruct
    public void register() {
        taskQueue.register(GenerationQueues.PREPARE_FILE, instrumented(prepareFile::handle));
        taskQueue.register(GenerationQueues.TRANSCRIBE_WINDOW, instrumented(transcribeWindow::handle));
        taskQueue.register(GenerationQueues.TRANSCRIBE_WINDOW_DLQ, instrumented(transcribeWindow::handleDeadLetter));
        taskQueue.register(GenerationQueues.CHUNK_INPUT, instrumented(chunkInput::handle));
        taskQueue.register(GenerationQueues.CONCEPT, instrumented(concept::handle));
        taskQueue.register(GenerationQueues.GENERATE, instrumented(generate::handle));
        taskQueue.register(GenerationQueues.FILTER, instrumented(filter::handle));
    }

    private TaskHandler instrumented(Consumer<TaskEnvelope> handler) {
        return envelope -> {
            try {
                metrics.handle(envelope.queue(), envelope.receiveCount(), () -> handler.accept(envelope));
            } finally {
                progress.report(QueueMessage.fromJson(envelope.body()).jobId());
            }
        };
    }
}
