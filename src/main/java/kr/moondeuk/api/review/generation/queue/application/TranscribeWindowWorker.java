package kr.moondeuk.api.review.generation.queue.application;

import java.time.Duration;
import java.time.Instant;

import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import kr.moondeuk.api.review.generation.application.staged.StagedSettings;
import kr.moondeuk.api.review.generation.application.staged.TranscribeStage;
import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.pdf.PdfSliceArtifact;
import kr.moondeuk.api.review.generation.queue.domain.GenerationChunking;
import kr.moondeuk.api.review.generation.queue.domain.GenerationWindow;
import kr.moondeuk.api.review.generation.queue.repository.GenerationChunkingRepository;
import kr.moondeuk.api.review.generation.queue.repository.GenerationWindowRepository;
import kr.moondeuk.api.review.generation.repository.QuizGenerationJobRepository;
import kr.moondeuk.api.shared.infrastructure.queue.QueueProperties;
import kr.moondeuk.api.shared.infrastructure.queue.TaskEnvelope;
import kr.moondeuk.api.shared.infrastructure.queue.TaskQueue;
import lombok.extern.slf4j.Slf4j;

// ① 창 전사 워커(DEV-694, transcribe-window). 창 하나를 전사해 PENDING → DONE(본문)과 파일 창 완료 수를 한 트랜잭션에서 바꾸고,
// 커밋 뒤 chunk-input(깨우기 신호)을 낸다. 청킹은 순서대로만 소비하지만 이 신호는 순서를 신경 쓰지 않는다 — 청킹 워커가 잠근 뒤
// next_window 부터 연속으로 끝난 창을 이어서 처리하므로, 어떤 창의 신호든 그때까지 끝난 창을 모두 소비한다.
// 끝내 실패한 창(마지막 수신의 오류·DLQ 리스너)은 FAILED 로 기록하고 역시 신호를 낸다 — 청킹은 그 창을 빈 창으로 넘긴다.
// 이미 끝난 창을 다시 받으면 신호만 다시 낸다(커밋 뒤 발행 유실 복구). 전사 LLM 리미터는 TranscribeStage 가 잡는다.
// 창을 꺼내면 전사하기 전에 같은 퀴즈 생성 작업의 다음 창을 큐에 세운다(TranscribeWindowReleaser) — 큐에 선 창이 퀴즈 생성 작업마다
// 같은 수라 여러 작업이 번갈아 처리된다.
@Slf4j
@Component
public class TranscribeWindowWorker {

    private final GenerationChunkingRepository chunkings;
    private final GenerationWindowRepository windows;
    private final QuizGenerationJobRepository jobRepository;
    private final TranscribeStage transcribeStage;
    private final StagedSettings settings;
    private final TaskQueue taskQueue;
    private final int maxReceive;
    private final TransactionTemplate transaction;
    private final QueueMetrics metrics;
    private final TranscribeWindowReleaser releaser;

    public TranscribeWindowWorker(GenerationChunkingRepository chunkings, GenerationWindowRepository windows,
                                  QuizGenerationJobRepository jobRepository, TranscribeStage transcribeStage,
                                  StagedSettings settings, TaskQueue taskQueue,
                                  QueueProperties properties, PlatformTransactionManager transactionManager,
                                  QueueMetrics metrics, TranscribeWindowReleaser releaser) {
        this.chunkings = chunkings;
        this.windows = windows;
        this.jobRepository = jobRepository;
        this.transcribeStage = transcribeStage;
        this.settings = settings;
        this.taskQueue = taskQueue;
        this.maxReceive = properties.spec(GenerationQueues.TRANSCRIBE_WINDOW).maxReceive();
        this.transaction = new TransactionTemplate(transactionManager);
        this.metrics = metrics;
        this.releaser = releaser;
    }

    public void handle(TaskEnvelope envelope) {
        QueueWorkerContext.run(envelope, message -> {
            GenerationWindow window = windows.findById(message.unitId()).orElse(null);
            if (window == null) {
                log.warn("전사할 창 행이 없음 — 무시");
                return;
            }
            if (window.status() == GenerationWindow.Status.PENDING) {
                started(window);
                transcribe(envelope, window);
            }
            publishChunkInput(window);
        });
    }

    // DLQ — 러너가 끝내 처리하지 못한 창. 전사가 먼저 끝났으면 PENDING 이 아니라 결과를 지우지 않는다
    public void handleDeadLetter(TaskEnvelope envelope) {
        QueueWorkerContext.run(envelope, message -> windows.findById(message.unitId()).ifPresent(window -> {
            markFailed(window, "전사 메시지가 DLQ 로 이동");
            publishChunkInput(window);
        }));
    }

    // 꺼낸 시각을 남기고(처음 꺼낼 때만) 이 퀴즈 생성 작업의 다음 창을 세운다. 재전달로 다시 받은 창도 다음 창 세우기는 부른다 —
    // 큐에 이미 서 있으면 아무것도 안 하고, 앞선 수신이 세우기 전에 죽었으면 여기서 잇는다
    private void started(GenerationWindow window) {
        if (windows.markStarted(window.id()) && window.publishedAt() != null) {
            metrics.windowWait(Duration.between(window.publishedAt(), Instant.now()));
        }
        releaser.release(window.jobId());
    }

    private void transcribe(TaskEnvelope envelope, GenerationWindow window) {
        // 잡이 진행 중이 아니거나 파일이 이미 끝났으면 전사 LLM 을 부르기 전에 빈 창으로 넘긴다(DEV-697·DEV-705)
        String stop = QueueJobGuard.stopReason(jobRepository.findById(window.jobId()), window.jobId(), chunkingOf(window),
                window.fileId());
        if (stop != null) {
            log.warn("창 전사 중단 — {} [window={}]", stop, window.windowIndex());
            markFailed(window, stop);
            return;
        }
        TranscribeStage.WindowTranscript transcript;
        try {
            transcript = transcribeStage.transcribeWindow(
                    new PdfSliceArtifact("", window.pageStart(), window.pageEnd(), null, window.s3Key()),
                    settings.prompts(), settings.models().transcribe());
        } catch (RuntimeException e) {
            if (!QueueFailures.isPermanent(e, envelope, maxReceive)) {
                throw QueueFailures.retryLater(e);
            }
            // 영구 실패 ERROR 는 QueueFailures 가 남긴다 — 빈 창으로 넘긴다
            markFailed(window, FileCompletion.messageOf(e));
            return;
        }
        transaction.executeWithoutResult(status -> {
            if (windows.markDone(window.id(), transcript.body(), transcript.durationMs())) {
                chunkingOf(window).ifPresent(chunking -> chunkings.windowFinished(chunking.id(), false));
            }
        });
    }

    private void markFailed(GenerationWindow window, String message) {
        transaction.executeWithoutResult(status -> {
            if (windows.markFailed(window.id(), message)) {
                metrics.unitFailed("window");
                chunkingOf(window).ifPresent(chunking -> chunkings.windowFinished(chunking.id(), true));
            }
        });
    }

    private java.util.Optional<GenerationChunking> chunkingOf(GenerationWindow window) {
        return chunkings.find(window.jobId(), window.fileId());
    }

    private void publishChunkInput(GenerationWindow window) {
        taskQueue.publish(GenerationQueues.CHUNK_INPUT,
                new QueueMessage(window.jobId(), window.fileId(), window.id()).toJson());
    }
}
