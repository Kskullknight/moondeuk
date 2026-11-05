package kr.moondeuk.api.review.generation.queue.application;

import java.util.ArrayList;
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

// ⓪ 파일 준비 워커(DEV-694, prepare-file). 파일 청킹 행이 PREPARING 일 때 한 번:
//   PDF 계열 — 창만 잘라(S3 에 창 PDF) 창 행을 PENDING 으로 두고, 커밋 뒤 창마다 transcribe-window 를 낸다.
//   md·txt   — 원문을 창 0 하나(DONE)로 두고, 커밋 뒤 chunk-input 을 낸다.
// 창 수 확정(PREPARING → TRANSCRIBING/CHUNKING)과 창 행 삽입은 한 트랜잭션 — 중복 전달이 겹치면 진 쪽은 아무것도 남기지 않는다.
// 이미 지난 파일을 다시 받으면 다음 단계 메시지만 다시 낸다(커밋 뒤 발행 유실 복구). 영구 오류는 파일 실패, 일시 오류는 던진다.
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
    private final int maxReceive;
    private final TransactionTemplate transaction;

    public PrepareFileWorker(GenerationChunkingRepository chunkings, GenerationWindowRepository windows,
                             QuizGenerationJobRepository jobRepository, ContentRepository contents,
                             StagedSourceText sourceText, TranscribeStage transcribeStage,
                             StagedSettings settings, FileCompletion fileCompletion, TaskQueue taskQueue,
                             QueueProperties properties, PlatformTransactionManager transactionManager) {
        this.chunkings = chunkings;
        this.windows = windows;
        this.jobRepository = jobRepository;
        this.contents = contents;
        this.sourceText = sourceText;
        this.transcribeStage = transcribeStage;
        this.settings = settings;
        this.fileCompletion = fileCompletion;
        this.taskQueue = taskQueue;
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
            case PREPARING -> prepare(envelope, chunking);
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
                prepareWindows(chunking, transcribeStage.sliceWindows(content, settings.options()));
            } else {
                preparePlain(chunking, sourceText.readPlain(content));
            }
        } catch (RuntimeException e) {
            if (!QueueFailures.isPermanent(e, envelope, maxReceive)) {
                throw e;
            }
            fileCompletion.fail(chunking.jobId(), chunking.fileId(), QuizGenerationFailureCode.from(e),
                    FileCompletion.messageOf(e));
        }
    }

    private void prepareWindows(GenerationChunking chunking, List<PdfSliceArtifact> slices) {
        List<GenerationWindow> rows = new ArrayList<>(slices.size());
        for (int i = 0; i < slices.size(); i++) {
            PdfSliceArtifact slice = slices.get(i);
            rows.add(GenerationWindow.pending(UUID.randomUUID().toString(), chunking.jobId(), chunking.fileId(), i,
                    slice.pageStart(), slice.pageEnd(), slice.s3Key()));
        }
        Boolean won = transaction.execute(status -> {
            if (!chunkings.startWindows(chunking.id(), rows.size(), GenerationChunking.Status.TRANSCRIBING)) {
                return false;
            }
            windows.insertAll(rows);
            return true;
        });
        if (Boolean.TRUE.equals(won)) {
            log.info("큐 파일 준비 — 창 {}개 [job={}, file={}]", rows.size(), chunking.jobId(), chunking.fileId());
            rows.forEach(this::publishTranscribe);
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

    private void republishPendingWindows(GenerationChunking chunking) {
        windows.findAllByFile(chunking.jobId(), chunking.fileId()).stream()
                .filter(window -> window.status() == GenerationWindow.Status.PENDING)
                .forEach(this::publishTranscribe);
    }

    private void publishTranscribe(GenerationWindow window) {
        taskQueue.publish(GenerationQueues.TRANSCRIBE_WINDOW,
                new QueueMessage(window.jobId(), window.fileId(), window.id()).toJson());
    }

    private void publishChunkInput(GenerationChunking chunking) {
        taskQueue.publish(GenerationQueues.CHUNK_INPUT, QueueMessage.ofFile(chunking.jobId(), chunking.fileId()).toJson());
    }
}
