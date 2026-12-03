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
import kr.moondeuk.api.review.generation.queue.repository.FairReleaseRepository;
import kr.moondeuk.api.review.generation.queue.repository.FairReleaseRepository.Stage;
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
// 상태가 기준 시간보다 오래 그대로인 단위를 찾아 다음 단계 메시지를 다시 낸다(멱등이라 중복은 무해). 원래 큐에 메시지가 남아 있으면
// 기준을 BUSY_QUEUE_THRESHOLD 로 늘린다 — 큐가 밀려 차례를 기다리는 단위를 유실로 오판하지 않게(DEV-695). 기준 시간은 그 단계의 가시성보다 길게 —
// 처리 중인 단위를 정체로 오판해 같은 LLM 을 두 번 부르지 않게. 재발행은 updated_at 조건부 선점이라 태스크가 여럿이어도 한 번.
// 같은 단위를 MAX_REPUBLISH 번 다시 내도 그대로면 그 단위를 실패로 흘린다(창은 빈 창, 청크·묶음은 실패, 준비는 파일 실패) —
// 카운터가 멈추지 않게. 청킹 신호는 처리할 창이 없으면 아무것도 안 하므로 횟수를 세지 않는다.
// 재발행·포기 수는 다시 낸 큐 이름을 stage 로 세고, 끝에 RUNNING 큐 잡 수를 게이지로 올린다(DEV-695).
// 번갈아 내보내는 단계(FairReleaser — 파일 준비·전사·개념·생성·필터)마다, 큐 밖에서 기다리는 단위가 남은 퀴즈 생성 작업은 내보내기 규칙을
// 다시 부른다 — 워커가 단위를 꺼내고 다음 단위를 세우기 전에 죽으면 끊긴다. 큐 밖 단위는 정체로 보지 않는다(QueueSweepRepository).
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
    // 원래 큐에 메시지가 남아 있을 때의 정체 기준(DEV-695) — 큐가 밀려 차례를 기다리는 단위를 유실로 오판해 같은 LLM 을 두 번 부르지 않게.
    // 큐가 계속 바빠도 메시지를 정말 잃은 단위가 영영 묻히지 않도록 이 시간이 지나면 다시 낸다
    static final Duration BUSY_QUEUE_THRESHOLD = Duration.ofMinutes(30);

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
    private final QueueMetrics metrics;
    private final FairReleaser releaser;
    private final FairReleaseRepository fairRelease;

    public QueueJobSweeper(QueueSweepRepository sweep, GenerationWindowRepository windows,
                    GenerationChunkingRepository chunkings, GenerationChunkRepository chunks,
                    GenerationBatchRepository batches, ChunkCompletion chunkCompletion, FileCompletion fileCompletion,
                    JobCompletion jobCompletion, TaskQueue taskQueue, PlatformTransactionManager transactionManager,
                    Clock clock, QueueMetrics metrics, FairReleaser releaser,
                    FairReleaseRepository fairRelease) {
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
        this.metrics = metrics;
        this.releaser = releaser;
        this.fairRelease = fairRelease;
    }

    @Scheduled(fixedDelayString = "${app.review.generation.queue.sweeper.interval:PT1M}",
            initialDelayString = "${app.review.generation.queue.sweeper.interval:PT1M}")
    public void sweep() {
        section("파일 준비", this::sweepPreparing);
        section("창 전사", this::sweepWindows);
        section("청킹 신호", this::sweepChunking);
        section("개념", this::sweepChunks);
        section("생성·필터", this::sweepBatches);
        // 멈춘 단위를 포기해 자리가 난 작업도 같은 주기에 이어지도록 정체 단계들 뒤에 둔다
        section("끊긴 내보내기", this::sweepHeld);
        section("파일 마무리", this::sweepFinalizing);
        section("잡 마무리", this::sweepJobs);
        section("활성 잡 수", () -> metrics.activeJobs(sweep.countRunningJobs()));
    }

    private void sweepPreparing() {
        republish(GenerationQueues.PREPARE_FILE, Table.CHUNKING, "PREPARING", PREPARE,
                row -> publish(GenerationQueues.PREPARE_FILE, QueueMessage.ofFile(row.jobId(), row.fileId())),
                row -> fileCompletion.fail(row.jobId(), row.fileId(), QuizGenerationFailureCode.UNKNOWN,
                        "파일 준비가 멈췄습니다."));
    }

    private void sweepWindows() {
        republish(GenerationQueues.TRANSCRIBE_WINDOW, Table.WINDOW, "PENDING", TRANSCRIBE,
                row -> publish(GenerationQueues.TRANSCRIBE_WINDOW, new QueueMessage(row.jobId(), row.fileId(), row.id())),
                row -> {
                    transaction.executeWithoutResult(status -> {
                        if (windows.markFailed(row.id(), "전사가 멈춤")) {
                            metrics.unitFailed("window");
                            chunkings.find(row.jobId(), row.fileId())
                                    .ifPresent(chunking -> chunkings.windowFinished(chunking.id(), true));
                        }
                    });
                    publish(GenerationQueues.CHUNK_INPUT, QueueMessage.ofFile(row.jobId(), row.fileId()));
                });
    }

    // 큐 밖 단위가 남은 퀴즈 생성 작업 — 큐에 선 단위가 있으면 아무것도 안 하므로 정상 진행 중인 작업에는 영향이 없다
    private void sweepHeld() {
        for (Stage stage : Stage.values()) {
            for (String jobId : fairRelease.jobsWithHeld(stage, LIMIT)) {
                int released = releaser.release(stage, jobId);
                if (released > 0) {
                    log.warn("끊긴 내보내기를 이음 [stage={}, job={}, released={}]", stage, jobId, released);
                    metrics.republished(FairReleaser.queueOf(stage) + "-release");
                }
            }
        }
    }

    // 창을 받는 중인 파일 — 처리할 창이 없으면 신호는 아무것도 안 하므로 횟수를 세지 않는다
    private void sweepChunking() {
        Duration threshold = effective(GenerationQueues.CHUNK_INPUT, CHUNK_INPUT);
        for (String status : new String[] {"TRANSCRIBING", "CHUNKING"}) {
            for (Stalled row : sweep.stalled(Table.CHUNKING, status, before(threshold), LIMIT)) {
                inContext(row, () -> {
                    if (sweep.claim(Table.CHUNKING, row.id(), status, before(threshold)).isPresent()) {
                        metrics.republished(GenerationQueues.CHUNK_INPUT);
                        publish(GenerationQueues.CHUNK_INPUT, QueueMessage.ofFile(row.jobId(), row.fileId()));
                    }
                });
            }
        }
    }

    private void sweepChunks() {
        republish(GenerationQueues.CONCEPT, Table.CHUNK, "PENDING", CONCEPT,
                row -> publish(GenerationQueues.CONCEPT, new QueueMessage(row.jobId(), row.fileId(), row.id())),
                row -> {
                    Boolean allDone = transaction.execute(status -> {
                        if (!chunks.markFailed(row.id(), "concept", "개념 단계가 멈춤")) {
                            return false;
                        }
                        metrics.unitFailed("chunk");
                        return chunkCompletion.chunkFinished(row.jobId(), row.fileId());
                    });
                    if (Boolean.TRUE.equals(allDone)) {
                        fileCompletion.complete(row.jobId(), row.fileId());
                    }
                });
    }

    private void sweepBatches() {
        Consumer<Stalled> giveUp = row -> batches.findById(row.id()).ifPresent(batch ->
                GenerateWorker.failBatch(batch, "묶음이 멈춤", chunkCompletion, fileCompletion, batches, transaction,
                        metrics));
        republish(GenerationQueues.GENERATE, Table.BATCH, GenerationBatch.Status.PENDING.name(), GENERATE,
                row -> publish(GenerationQueues.GENERATE, new QueueMessage(row.jobId(), row.fileId(), row.id())), giveUp);
        republish(GenerationQueues.FILTER, Table.BATCH, GenerationBatch.Status.GENERATED.name(), FILTER,
                row -> publish(GenerationQueues.FILTER, new QueueMessage(row.jobId(), row.fileId(), row.id())), giveUp);
    }

    private void sweepFinalizing() {
        for (Stalled row : sweep.stalled(Table.CHUNKING, "ALL_CHUNKS_DONE", before(ALL_CHUNKS_DONE), LIMIT)) {
            inContext(row, () -> {
                if (sweep.claim(Table.CHUNKING, row.id(), "ALL_CHUNKS_DONE", before(ALL_CHUNKS_DONE)).isPresent()) {
                    fileCompletion.complete(row.jobId(), row.fileId());
                }
            });
        }
        for (Stalled row : sweep.stalled(Table.CHUNKING, "FINALIZING", before(FINALIZING), LIMIT)) {
            inContext(row, () -> {
                if (sweep.revertFinalizing(row.id(), before(FINALIZING))) {
                    log.warn("멈춘 파일 마무리를 되돌려 다시 부른다 [job={}, file={}]", row.jobId(), row.fileId());
                    fileCompletion.complete(row.jobId(), row.fileId());
                }
            });
        }
    }

    private void sweepJobs() {
        for (String jobId : sweep.settledRunningJobs(before(JOB), LIMIT)) {
            QueueWorkerContext.run(jobId, null, null, () -> {
                log.warn("모든 파일이 끝났는데 RUNNING 인 큐 잡 — 마무리를 다시 부른다 [job={}]", jobId);
                jobCompletion.complete(jobId);
            });
        }
    }

    private void republish(String stage, Table table, String status, Duration stageThreshold, Consumer<Stalled> again,
                           Consumer<Stalled> giveUp) {
        Duration threshold = effective(stage, stageThreshold);
        for (Stalled row : sweep.stalled(table, status, before(threshold), LIMIT)) {
            inContext(row, () -> {
                OptionalInt count = sweep.claim(table, row.id(), status, before(threshold));
                if (count.isEmpty()) {
                    return;
                }
                if (count.getAsInt() > MAX_REPUBLISH) {
                    log.error("정체 단위 포기 — 실패로 흘린다 [table={}, id={}, republished={}, job={}, file={}]", table,
                            row.id(), count.getAsInt() - 1, row.jobId(), row.fileId());
                    metrics.stuck(stage);
                    giveUp.accept(row);
                } else {
                    log.warn("정체 단위 재발행 [table={}, status={}, id={}, count={}, job={}, file={}]", table, status,
                            row.id(), count.getAsInt(), row.jobId(), row.fileId());
                    metrics.republished(stage);
                    again.accept(row);
                }
            });
        }
    }

    // 스케줄러 스레드엔 워커의 MDC 가 없다 — 단위를 다루는 동안(로그·그 안에서 부르는 파일/잡 마무리) 잡·파일·단위 ID 를 둔다(DEV-705)
    private static void inContext(Stalled row, Runnable work) {
        QueueWorkerContext.run(row.jobId(), row.fileId(), row.id(), work);
    }

    // 원래 큐에 메시지가 남아 있으면(대기·처리 중) 단위는 아직 차례를 기다리는 중일 수 있다 — 기준을 상한으로 늘린다.
    // 큐 조회가 실패하면 단계 기준 그대로(재발행은 멱등이라 무해, 늦게 메우는 쪽보다 낫다)
    private Duration effective(String queue, Duration stageThreshold) {
        try {
            if (taskQueue.backlog(queue) == 0) {
                return stageThreshold;
            }
            return BUSY_QUEUE_THRESHOLD.compareTo(stageThreshold) > 0 ? BUSY_QUEUE_THRESHOLD : stageThreshold;
        } catch (RuntimeException e) {
            log.warn("큐 적체 조회 실패 — 단계 기준으로 판정 [queue={}]: {}", queue, e.getMessage());
            return stageThreshold;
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
