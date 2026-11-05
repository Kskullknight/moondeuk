package kr.moondeuk.api.review.generation.queue.application;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.OptionalInt;
import java.util.function.Consumer;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import kr.moondeuk.api.review.generation.domain.QuizGenerationFailureCode;
import kr.moondeuk.api.review.generation.queue.domain.GenerationBatch;
import kr.moondeuk.api.review.generation.queue.repository.GenerationBatchRepository;
import kr.moondeuk.api.review.generation.queue.repository.GenerationChunkRepository;
import kr.moondeuk.api.review.generation.queue.repository.GenerationChunkingRepository;
import kr.moondeuk.api.review.generation.queue.repository.GenerationWindowRepository;
import kr.moondeuk.api.review.generation.queue.repository.QueueSweepRepository;
import kr.moondeuk.api.review.generation.queue.repository.QueueSweepRepository.Stalled;
import kr.moondeuk.api.review.generation.queue.repository.QueueSweepRepository.Table;
import kr.moondeuk.api.shared.infrastructure.queue.TaskQueue;
import lombok.extern.slf4j.Slf4j;

// 큐 경로 정체 감시(DEV-694) — 1분마다. 워커는 커밋 뒤에 다음 메시지를 내므로 그 사이 죽거나 발행이 실패하면 단위가 멈춘다.
// 상태가 기준 시간보다 오래 그대로인 단위를 찾아 다음 단계 메시지를 다시 낸다(멱등이라 중복은 무해). 기준 시간은 그 단계의 가시성보다 길게 —
// 처리 중인 단위를 정체로 오판해 같은 LLM 을 두 번 부르지 않게. 재발행은 updated_at 조건부 선점이라 태스크가 여럿이어도 한 번.
// 같은 단위를 MAX_REPUBLISH 번 다시 내도 그대로면 그 단위를 실패로 흘린다(창은 빈 창, 청크·묶음은 실패, 준비는 파일 실패) —
// 카운터가 멈추지 않게. 청킹 신호는 처리할 창이 없으면 아무것도 안 하므로 횟수를 세지 않는다.
// 모든 청크가 끝났는데 마무리가 안 된 파일, 마무리 선점 뒤 멈춘 파일, 모든 파일이 끝났는데 RUNNING 인 잡은 마무리를 다시 부른다.
@Slf4j
@Component
@ConditionalOnProperty(name = "app.review.generation.queue.sweeper.enabled", havingValue = "true", matchIfMissing = true)
public class QueueJobSweeper {

    static final int MAX_REPUBLISH = 5;
    private static final int LIMIT = 50;
    private static final Duration PREPARE = Duration.ofMinutes(10);
    private static final Duration TRANSCRIBE = Duration.ofMinutes(6);
    private static final Duration CHUNK_INPUT = Duration.ofMinutes(2);
    private static final Duration CONCEPT = Duration.ofMinutes(4);
    private static final Duration GENERATE = Duration.ofMinutes(5);
    private static final Duration FILTER = Duration.ofMinutes(6);
    private static final Duration ALL_CHUNKS_DONE = Duration.ofMinutes(2);
    private static final Duration FINALIZING = Duration.ofMinutes(10);
    private static final Duration JOB = Duration.ofMinutes(2);

    private final QueueSweepRepository sweep;
    private final GenerationWindowRepository windows;
    private final GenerationChunkingRepository chunkings;
    private final GenerationChunkRepository chunks;
    private final GenerationBatchRepository batches;
    private final ChunkCompletion chunkCompletion;
    private final FileCompletion fileCompletion;
    private final JobCompletion jobCompletion;
    private final TaskQueue taskQueue;
    private final TransactionTemplate transaction;
    private final Clock clock;

    public QueueJobSweeper(QueueSweepRepository sweep, GenerationWindowRepository windows,
                    GenerationChunkingRepository chunkings, GenerationChunkRepository chunks,
                    GenerationBatchRepository batches, ChunkCompletion chunkCompletion, FileCompletion fileCompletion,
                    JobCompletion jobCompletion, TaskQueue taskQueue, PlatformTransactionManager transactionManager,
                    Clock clock) {
        this.sweep = sweep;
        this.windows = windows;
        this.chunkings = chunkings;
        this.chunks = chunks;
        this.batches = batches;
        this.chunkCompletion = chunkCompletion;
        this.fileCompletion = fileCompletion;
        this.jobCompletion = jobCompletion;
        this.taskQueue = taskQueue;
        this.transaction = new TransactionTemplate(transactionManager);
        this.clock = clock;
    }

    @Scheduled(fixedDelayString = "${app.review.generation.queue.sweeper.interval:PT1M}",
            initialDelayString = "${app.review.generation.queue.sweeper.interval:PT1M}")
    public void sweep() {
        section("파일 준비", this::sweepPreparing);
        section("창 전사", this::sweepWindows);
        section("청킹 신호", this::sweepChunking);
        section("개념", this::sweepChunks);
        section("생성·필터", this::sweepBatches);
        section("파일 마무리", this::sweepFinalizing);
        section("잡 마무리", this::sweepJobs);
    }

    private void sweepPreparing() {
        republish(Table.CHUNKING, "PREPARING", PREPARE,
                row -> publish(GenerationQueues.PREPARE_FILE, QueueMessage.ofFile(row.jobId(), row.fileId())),
                row -> fileCompletion.fail(row.jobId(), row.fileId(), QuizGenerationFailureCode.UNKNOWN,
                        "파일 준비가 멈췄습니다."));
    }

    private void sweepWindows() {
        republish(Table.WINDOW, "PENDING", TRANSCRIBE,
                row -> publish(GenerationQueues.TRANSCRIBE_WINDOW, new QueueMessage(row.jobId(), row.fileId(), row.id())),
                row -> {
                    transaction.executeWithoutResult(status -> {
                        if (windows.markFailed(row.id(), "전사가 멈춤")) {
                            chunkings.find(row.jobId(), row.fileId())
                                    .ifPresent(chunking -> chunkings.windowFinished(chunking.id(), true));
                        }
                    });
                    publish(GenerationQueues.CHUNK_INPUT, QueueMessage.ofFile(row.jobId(), row.fileId()));
                });
    }

    // 창을 받는 중인 파일 — 처리할 창이 없으면 신호는 아무것도 안 하므로 횟수를 세지 않는다
    private void sweepChunking() {
        for (String status : new String[] {"TRANSCRIBING", "CHUNKING"}) {
            for (Stalled row : sweep.stalled(Table.CHUNKING, status, before(CHUNK_INPUT), LIMIT)) {
                if (sweep.claim(Table.CHUNKING, row.id(), status, before(CHUNK_INPUT)).isPresent()) {
                    publish(GenerationQueues.CHUNK_INPUT, QueueMessage.ofFile(row.jobId(), row.fileId()));
                }
            }
        }
    }

    private void sweepChunks() {
        republish(Table.CHUNK, "PENDING", CONCEPT,
                row -> publish(GenerationQueues.CONCEPT, new QueueMessage(row.jobId(), row.fileId(), row.id())),
                row -> {
                    Boolean allDone = transaction.execute(status -> chunks.markFailed(row.id(), "concept", "개념 단계가 멈춤")
                            && chunkCompletion.chunkFinished(row.jobId(), row.fileId()));
                    if (Boolean.TRUE.equals(allDone)) {
                        fileCompletion.complete(row.jobId(), row.fileId());
                    }
                });
    }

    private void sweepBatches() {
        Consumer<Stalled> giveUp = row -> batches.findById(row.id()).ifPresent(batch ->
                GenerateWorker.failBatch(batch, "묶음이 멈춤", chunkCompletion, fileCompletion, batches, transaction));
        republish(Table.BATCH, GenerationBatch.Status.PENDING.name(), GENERATE,
                row -> publish(GenerationQueues.GENERATE, new QueueMessage(row.jobId(), row.fileId(), row.id())), giveUp);
        republish(Table.BATCH, GenerationBatch.Status.GENERATED.name(), FILTER,
                row -> publish(GenerationQueues.FILTER, new QueueMessage(row.jobId(), row.fileId(), row.id())), giveUp);
    }

    private void sweepFinalizing() {
        for (Stalled row : sweep.stalled(Table.CHUNKING, "ALL_CHUNKS_DONE", before(ALL_CHUNKS_DONE), LIMIT)) {
            if (sweep.claim(Table.CHUNKING, row.id(), "ALL_CHUNKS_DONE", before(ALL_CHUNKS_DONE)).isPresent()) {
                fileCompletion.complete(row.jobId(), row.fileId());
            }
        }
        for (Stalled row : sweep.stalled(Table.CHUNKING, "FINALIZING", before(FINALIZING), LIMIT)) {
            if (sweep.revertFinalizing(row.id(), before(FINALIZING))) {
                log.warn("멈춘 파일 마무리를 되돌려 다시 부른다 [job={}, file={}]", row.jobId(), row.fileId());
                fileCompletion.complete(row.jobId(), row.fileId());
            }
        }
    }

    private void sweepJobs() {
        for (String jobId : sweep.settledRunningJobs(before(JOB), LIMIT)) {
            log.warn("모든 파일이 끝났는데 RUNNING 인 큐 잡 — 마무리를 다시 부른다 [job={}]", jobId);
            jobCompletion.complete(jobId);
        }
    }

    private void republish(Table table, String status, Duration threshold, Consumer<Stalled> again,
                           Consumer<Stalled> giveUp) {
        for (Stalled row : sweep.stalled(table, status, before(threshold), LIMIT)) {
            OptionalInt count = sweep.claim(table, row.id(), status, before(threshold));
            if (count.isEmpty()) {
                continue;
            }
            if (count.getAsInt() > MAX_REPUBLISH) {
                log.error("정체 단위 포기 — 실패로 흘린다 [table={}, id={}, republished={}]", table, row.id(),
                        count.getAsInt() - 1);
                giveUp.accept(row);
            } else {
                log.warn("정체 단위 재발행 [table={}, status={}, id={}, count={}]", table, status, row.id(),
                        count.getAsInt());
                again.accept(row);
            }
        }
    }

    private Instant before(Duration threshold) {
        return clock.instant().minus(threshold);
    }

    private void publish(String queue, QueueMessage message) {
        taskQueue.publish(queue, message.toJson());
    }

    private static void section(String name, Runnable work) {
        try {
            work.run();
        } catch (RuntimeException e) {
            log.error("정체 감시 실패: {}", name, e);
        }
    }
}
