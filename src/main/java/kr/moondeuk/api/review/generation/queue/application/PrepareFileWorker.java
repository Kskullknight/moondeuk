package kr.moondeuk.api.review.generation.queue.application;

import java.util.List;
import java.util.UUID;

import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import kr.moondeuk.api.content.domain.Content;
import kr.moondeuk.api.content.repository.ContentRepository;
import kr.moondeuk.api.review.generation.application.staged.StagedSettings;
import kr.moondeuk.api.review.generation.application.staged.StagedSourceText;
import kr.moondeuk.api.review.generation.application.staged.TranscribeStage;
import kr.moondeuk.api.review.generation.domain.QuizGenerationFailureCode;
import kr.moondeuk.api.review.generation.exception.ContentNotFoundException;
import kr.moondeuk.api.review.generation.exception.EmptyQuizSourceException;
import kr.moondeuk.api.review.generation.queue.domain.GenerationChunking;
import kr.moondeuk.api.review.generation.queue.domain.GenerationWindow;
import kr.moondeuk.api.review.generation.queue.repository.GenerationChunkingRepository;
import kr.moondeuk.api.review.generation.queue.repository.GenerationWindowRepository;
import kr.moondeuk.api.review.generation.queue.repository.FairReleaseRepository.Stage;
import kr.moondeuk.api.review.generation.repository.QuizGenerationJobRepository;
import kr.moondeuk.api.shared.infrastructure.queue.QueueProperties;
import kr.moondeuk.api.shared.infrastructure.queue.TaskEnvelope;
import kr.moondeuk.api.shared.infrastructure.queue.TaskQueue;
import lombok.extern.slf4j.Slf4j;

// ⓪ 파일 준비 워커(DEV-694, prepare-file). 파일 청킹 행이 PREPARING 일 때:
//   PDF 계열 — 창을 자르는 대로(DEV-702) 창 행을 PENDING 으로 넣고 내보내기 규칙(FairReleaser)을 부른다 — 이 퀴즈 생성
//             작업의 창이 큐에 서 있지 않으면 transcribe-window 를 내고, 서 있으면 창 행만 두고 차례를 기다린다. 마지막 창을 자르기 전에
//             앞 창의 전사·청킹이 시작된다(224쪽 자르기 54초를 첫 창이 기다리던 것). 자르는 동안 청킹 행은 PREPARING·창 수 NULL 이고,
//             창마다 updated_at 을 갱신한다(정체 감시 기준). 다 자르면 창 수를 확정하며(finishSlicing) 청킹 신호를 낸다.
//             창 행은 없을 때만 넣는다 — 자르다 멈춘 파일을 다시 받으면(재전달·정체 감시) 처음부터 다시 자르고 이미 있는 창은 건너뛴다.
//             파일이 이미 끝났으면(FAILED 등) 자르기를 멈춘다.
//   md·txt   — 원문을 창 0 하나(DONE)로 두고, 커밋 뒤 chunk-input 을 낸다(창 수 확정과 창 삽입이 한 트랜잭션).
// 다 자른 파일을 다시 받으면 다음 단계 메시지만 다시 낸다(커밋 뒤 발행 유실 복구). 영구 오류는 파일 실패(이미 넣은 창이 있어도), 일시 오류는 던진다.
// 슬라이싱은 PDF 를 로컬 임시 파일로 받아 하므로 파일당 한 워커가 한 번에 끝낸다(동시 처리 상한 1, FileFanoutLimiter 안).
@Slf4j
@Component
public class PrepareFileWorker {

    private final GenerationChunkingRepository chunkings;
    private final GenerationWindowRepository windows;
    private final QuizGenerationJobRepository jobRepository;
    private final ContentRepository contents;
    private final StagedSourceText sourceText;
    private final TranscribeStage transcribeStage;
    private final StagedSettings settings;
    private final FileCompletion fileCompletion;
    private final TaskQueue taskQueue;
    private final FairReleaser releaser;
    private final int maxReceive;
    private final TransactionTemplate transaction;

    public PrepareFileWorker(GenerationChunkingRepository chunkings, GenerationWindowRepository windows,
                             QuizGenerationJobRepository jobRepository, ContentRepository contents,
                             StagedSourceText sourceText, TranscribeStage transcribeStage,
                             StagedSettings settings, FileCompletion fileCompletion, TaskQueue taskQueue,
                             QueueProperties properties, PlatformTransactionManager transactionManager,
                             FairReleaser releaser) {
        this.chunkings = chunkings;
        this.windows = windows;
        this.jobRepository = jobRepository;
        this.contents = contents;
        this.sourceText = sourceText;
        this.transcribeStage = transcribeStage;
        this.settings = settings;
        this.fileCompletion = fileCompletion;
        this.taskQueue = taskQueue;
        this.releaser = releaser;
        this.maxReceive = properties.spec(GenerationQueues.PREPARE_FILE).maxReceive();
        this.transaction = new TransactionTemplate(transactionManager);
    }

    public void handle(TaskEnvelope envelope) {
        QueueWorkerContext.run(envelope, message -> handle(envelope, message));
    }

    private void handle(TaskEnvelope envelope, QueueMessage message) {
        GenerationChunking chunking = chunkings.find(message.jobId(), message.fileId()).orElse(null);
        if (chunking == null) {
            log.warn("준비할 파일 청킹 행이 없음 — 무시");
            return;
        }
        switch (chunking.status()) {
            case PREPARING -> {
                // 파일을 꺼냈다 — 같은 퀴즈 생성 작업의 다음 파일을 큐 맨 뒤에 세운다(그 사이 다른 작업의 파일이 먼저 준비된다)
                releaser.started(Stage.PREPARE, chunking.id(), chunking.jobId());
                prepare(envelope, chunking);
            }
            case TRANSCRIBING -> republishPendingWindows(chunking);
            case CHUNKING -> publishChunkInput(chunking);
            default -> {
            }
        }
    }

    private void prepare(TaskEnvelope envelope, GenerationChunking chunking) {
        // 잡이 진행 중이 아니면 자르기·전사를 시작하기 전에 바로 파일 실패(DEV-697)
        String stop = QueueJobGuard.stopReason(jobRepository.findById(chunking.jobId()), chunking.jobId());
        if (stop != null) {
            log.warn("큐 파일 준비 중단 — {} [file={}]", stop, chunking.fileId());
            fileCompletion.fail(chunking.jobId(), chunking.fileId(), QuizGenerationFailureCode.UNKNOWN, stop);
            return;
        }
        try {
            Content content = contents.findById(chunking.fileId())
                    .orElseThrow(() -> new ContentNotFoundException(chunking.fileId()));
            if (sourceText.transcribes(content)) {
                prepareWindows(chunking, content);
            } else {
                preparePlain(chunking, sourceText.readPlain(content));
            }
        } catch (SlicingClosed closed) {
            log.info("큐 파일 준비 중단 — 파일이 이미 준비 중이 아님 [file={}]", chunking.fileId());
        } catch (RuntimeException e) {
            if (!QueueFailures.isPermanent(e, envelope, maxReceive)) {
                throw QueueFailures.retryLater(e);
            }
            fileCompletion.fail(chunking.jobId(), chunking.fileId(), QuizGenerationFailureCode.from(e),
                    FileCompletion.messageOf(e));
        }
    }

    private void prepareWindows(GenerationChunking chunking, Content content) {
        long start = System.nanoTime();
        int[] next = {0};
        int[] published = {0};
        int total = transcribeStage.sliceWindows(content, settings.options(), slice -> {
            int index = next[0]++;
            GenerationWindow row = GenerationWindow.pending(UUID.randomUUID().toString(), chunking.jobId(),
                    chunking.fileId(), index, slice.pageStart(), slice.pageEnd(), slice.s3Key());
            Boolean inserted = transaction.execute(status ->
                    chunkings.windowSliced(chunking.id()) ? windows.insertIfAbsent(row) : null);
            if (inserted == null) {
                throw new SlicingClosed();
            }
            if (inserted) {
                releaser.release(Stage.TRANSCRIBE, chunking.jobId());
                if (published[0]++ == 0) {
                    log.info("큐 파일 준비 — 첫 창 공개 [window={}, pages={}-{}, ms={}]", index, slice.pageStart(),
                            slice.pageEnd(), ms(start));
                }
            }
        });
        if (chunkings.finishSlicing(chunking.id(), total)) {
            log.info("큐 파일 준비 — 창 {}개 [job={}, file={}, published={}, ms={}]", total, chunking.jobId(),
                    chunking.fileId(), published[0], ms(start));
            publishChunkInput(chunking);
        }
    }

    private static long ms(long startNanos) {
        return (System.nanoTime() - startNanos) / 1_000_000;
    }

    // 자르는 도중 파일이 준비 중이 아니게 됐다(실패·다른 워커가 다 자름) — 남은 창을 자르지 않고 끝낸다
    private static final class SlicingClosed extends RuntimeException {

        SlicingClosed() {
            super(null, null, false, false);
        }
    }

    private void preparePlain(GenerationChunking chunking, String text) {
        if (text.isBlank()) {
            throw new EmptyQuizSourceException();
        }
        Boolean won = transaction.execute(status -> {
            if (!chunkings.startWindows(chunking.id(), 1, GenerationChunking.Status.CHUNKING)) {
                return false;
            }
            windows.insertAll(List.of(GenerationWindow.done(UUID.randomUUID().toString(), chunking.jobId(),
                    chunking.fileId(), 0, text)));
            return true;
        });
        if (Boolean.TRUE.equals(won)) {
            publishChunkInput(chunking);
        }
    }

    // 이미 큐에 세운 창만 다시 낸다(커밋 뒤 발행 유실 복구) — 큐 밖에서 기다리는 창은 내보내기 규칙이 차례대로 세운다
    private void republishPendingWindows(GenerationChunking chunking) {
        windows.findAllByFile(chunking.jobId(), chunking.fileId()).stream()
                .filter(window -> window.status() == GenerationWindow.Status.PENDING && window.publishedAt() != null)
                .forEach(this::publishTranscribe);
        releaser.release(Stage.TRANSCRIBE, chunking.jobId());
    }

    private void publishTranscribe(GenerationWindow window) {
        taskQueue.publish(GenerationQueues.TRANSCRIBE_WINDOW,
                new QueueMessage(window.jobId(), window.fileId(), window.id()).toJson());
    }

    private void publishChunkInput(GenerationChunking chunking) {
        taskQueue.publish(GenerationQueues.CHUNK_INPUT, QueueMessage.ofFile(chunking.jobId(), chunking.fileId()).toJson());
    }
}
