package kr.moondeuk.api.review.generation.queue.application;

import java.time.Instant;
import java.time.Duration;
import java.util.concurrent.TimeUnit;

import io.micrometer.core.instrument.DistributionSummary;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

import kr.moondeuk.api.review.generation.application.staged.StagedSettings;
import kr.moondeuk.api.review.generation.domain.QuizGenerationFailureCode;
import kr.moondeuk.api.review.generation.domain.sentence.EmittedSegment;
import kr.moondeuk.api.review.generation.domain.sentence.FragmentSplitter;
import kr.moondeuk.api.review.generation.domain.sentence.FragmentSplitter.Fragment;
import kr.moondeuk.api.review.generation.domain.sentence.IncrementalBoundaryDetector;
import kr.moondeuk.api.review.generation.domain.sentence.StreamingChunkingState;
import kr.moondeuk.api.review.generation.infrastructure.ai.EmbeddingClient;
import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.chunk.Chunk;
import kr.moondeuk.api.review.generation.queue.domain.GenerationChunk;
import kr.moondeuk.api.review.generation.queue.domain.GenerationChunking;
import kr.moondeuk.api.review.generation.queue.domain.GenerationWindow;
import kr.moondeuk.api.review.generation.queue.repository.GenerationChunkRepository;
import kr.moondeuk.api.review.generation.queue.repository.GenerationChunkingRepository;
import kr.moondeuk.api.review.generation.queue.repository.FairReleaseRepository.Stage;
import kr.moondeuk.api.review.generation.queue.repository.GenerationWindowRepository;
import kr.moondeuk.api.shared.infrastructure.queue.QueueProperties;
import kr.moondeuk.api.shared.infrastructure.queue.TaskEnvelope;
import kr.moondeuk.api.shared.infrastructure.queue.TaskQueue;
import lombok.extern.slf4j.Slf4j;

// ② 청킹 워커(DEV-694, chunk-input). 메시지는 창 번호 없는 깨우기 신호 — 순서가 안 맞아도 되돌리지 않는다(SQS 는 되돌림도 수신 횟수로
// 세어 멀쩡한 창이 DLQ 로 간다). 처리:
//   0) 파일 임대(lease_until, DEV-695)를 얻는다 — 못 얻으면 다른 워커가 이 파일을 청킹 중이라 바로 끝(ACK). 같은 창 중복 임베딩 방지.
//   1) 잠금 없이 next_window 부터 연속으로 끝난(DONE·FAILED) 창을 최대 windowsPerTx 개 골라 문장 분할·임베딩을 미리 한다
//      (잠금을 쥔 채 Titan 을 부르면 커넥션을 오래 붙잡는다). FAILED 창은 빈 창이다.
//   2) 트랜잭션에서 파일 행을 FOR UPDATE 로 잠그고, next_window 가 그새 바뀌었으면 결과를 버리고 1) 부터 다시(최대 3회).
//      증분 판정기 상태(state_json)를 이어 써 창을 차례로 넣고, 마지막 창이면 finish 로 남은 구간을 내보낸다. 확정된 청크 행 삽입·커서 전진·
//      상태 저장·청크 수 증가를 한 트랜잭션에.
//   3) 커밋 뒤 새 청크마다 concept 을 내고, 임대를 푼 뒤 다음 창이 끝나 있으면 자기에게 신호를 한 번 더 낸다(트랜잭션을 짧게).
//      처리할 창이 없으면 그냥 끝(ACK).
// 창을 자르는 중(PREPARING, 창 수 NULL — DEV-702)에도 자른 창부터 소비하되 마지막으로 보지 않는다. 다 소비한 뒤 자르기가 끝나면
// (창 수 확정, 커서가 끝) 처리할 창이 없어도 finish 만 해 남은 구간을 내보낸다.
// 마지막 창까지 문장이 하나도 없으면 파일 실패(PDF 계열은 전사 결과 없음, md·txt 는 빈 자료). 처리 중 오류는 던져 재전달받되,
// 같은 파일이 연속 MAX_CHUNKING_ATTEMPTS 번 실패하면(판정 상태가 깨지는 등 결정적 오류) 파일을 실패로 끝낸다 — 커서 전진(성공)이
// 수를 0 으로 되돌리고(DEV-705), 커밋 뒤 SQS 발행 실패는 청킹 실패가 아니라 수에 넣지 않는다(정체 감시가 PENDING 청크를 다시 낸다).
@Slf4j
@Component
public class ChunkInputWorker {

    static final int MAX_CHUNKING_ATTEMPTS = 5;
    private static final int MAX_LOCK_RETRIES = 3;
    // 청크 문장을 이을 때의 구분자 — SentenceChunker 와 같다(단락을 꾸며내지 않도록 빈 줄이 아니라 줄바꿈)
    private static final String SENTENCE_JOIN = "\n";
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final GenerationChunkingRepository chunkings;
    private final GenerationWindowRepository windows;
    private final GenerationChunkRepository chunks;
    private final EmbeddingClient embeddingClient;
    private final IncrementalBoundaryDetector detector;
    private final FragmentSplitter splitter;
    private final FileCompletion fileCompletion;
    private final TaskQueue taskQueue;
    private final FairReleaser releaser;
    private final TransactionTemplate transaction;
    private final int windowsPerTx;
    private final MeterRegistry meterRegistry;
    private final Duration leaseDuration;

    public ChunkInputWorker(GenerationChunkingRepository chunkings, GenerationWindowRepository windows,
                            GenerationChunkRepository chunks, EmbeddingClient embeddingClient, StagedSettings settings,
                            FileCompletion fileCompletion, TaskQueue taskQueue, QueueProperties properties,
                            PlatformTransactionManager transactionManager,
                            @Value("${app.review.generation.queue.chunking.windows-per-tx:4}") int windowsPerTx,
                            MeterRegistry meterRegistry, FairReleaser releaser) {
        this.chunkings = chunkings;
        this.windows = windows;
        this.chunks = chunks;
        this.embeddingClient = embeddingClient;
        this.detector = settings.chunkDetector();
        this.splitter = new FragmentSplitter(FragmentSplitter.Unit.SENTENCE, settings.minFragmentChars());
        this.fileCompletion = fileCompletion;
        this.taskQueue = taskQueue;
        this.releaser = releaser;
        this.transaction = new TransactionTemplate(transactionManager);
        this.windowsPerTx = Math.max(1, windowsPerTx);
        this.meterRegistry = meterRegistry;
        // 임대 길이 = 이 큐의 가시성 — 워커가 죽어도 메시지가 다시 보일 즈음엔 임대도 풀려 있다
        this.leaseDuration = properties.spec(GenerationQueues.CHUNK_INPUT).visibility();
    }

    public void handle(TaskEnvelope envelope) {
        QueueWorkerContext.run(envelope, message -> {
            GenerationChunking chunking = chunkings.find(message.jobId(), message.fileId()).orElse(null);
            if (chunking == null || !chunking.acceptsWindows()) {
                return;
            }
            // 파일 임대(DEV-695) — 같은 파일을 다른 워커가 청킹 중이면 임베딩하지 않고 끝낸다. 그 워커가 끝난 창을 이어서 처리하고,
            // 임대를 푼 뒤 다음 창을 다시 확인하므로(releaseAndRecheck) 여기서 버린 신호의 일이 빠지지 않는다
            if (!chunkings.tryLease(chunking.id(), Instant.now(), Instant.now().plus(leaseDuration))) {
                return;
            }
            try {
                drain(chunking);
            } catch (RuntimeException e) {
                int attempts = chunkings.recordChunkingFailure(chunking.id());
                if (attempts < MAX_CHUNKING_ATTEMPTS) {
                    throw e;
                }
                log.error("청킹이 거듭 실패 — 파일을 실패로 끝낸다 [attempts={}]", attempts, e);
                fileCompletion.fail(chunking.jobId(), chunking.fileId(), QuizGenerationFailureCode.UNKNOWN,
                        FileCompletion.messageOf(e));
            } finally {
                releaseAndRecheck(chunking);
            }
        });
    }

    // 임대를 풀고 다음 창이 그새 끝나 있으면 자기 신호를 낸다 — 임대 중에 도착해 버려진 신호(창 DONE 커밋 → 신호 → 임대 보고 ACK)를
    // 메운다. 그 창의 DONE 은 버려진 신호보다 먼저 커밋됐으므로 풀고 난 뒤의 확인에서 반드시 보인다
    private void releaseAndRecheck(GenerationChunking chunking) {
        chunkings.releaseLease(chunking.id());
        GenerationChunking current = chunkings.find(chunking.jobId(), chunking.fileId()).orElse(null);
        if (current == null || !current.acceptsWindows()) {
            return;
        }
        boolean ready = current.allWindowsConsumed() || windows.findByIndex(current.jobId(), current.fileId(),
                current.nextWindow()).map(GenerationWindow::finished).orElse(false);
        if (ready) {
            publishQuietly(GenerationQueues.CHUNK_INPUT, QueueMessage.ofFile(current.jobId(), current.fileId()));
        }
    }

    // 커밋 뒤 발행 — 실패해도 던지지 않는다. 청킹 결과는 이미 커밋됐고 다시 받아도 다시 내지 않으므로, 유실은 정체 감시가 메운다
    private void publishQuietly(String queue, QueueMessage message) {
        try {
            taskQueue.publish(queue, message.toJson());
        } catch (RuntimeException e) {
            log.warn("청킹 뒤 발행 실패 — 정체 감시가 다시 낸다 [queue={}, unit={}]", queue, message.unitId(), e);
        }
    }

    private void drain(GenerationChunking chunking) {
        for (int attempt = 0; attempt < MAX_LOCK_RETRIES; attempt++) {
            GenerationChunking current = chunkings.find(chunking.jobId(), chunking.fileId()).orElse(null);
            if (current == null || !current.acceptsWindows()) {
                return;
            }
            Prepared ready = prepare(current);
            List<PreparedWindow> prepared = ready.windows();
            // 처리할 창이 없어도 창을 다 소비한 뒤 자르기가 끝났으면(DEV-702) 남은 구간만 내보낸다
            if (prepared.isEmpty() && !current.allWindowsConsumed()) {
                return;
            }
            phase("split", ready.splitNanos());
            phase("embed", ready.embedNanos());
            Outcome outcome = transaction.execute(status -> apply(current.jobId(), current.fileId(),
                    current.nextWindow(), prepared, ready));
            if (outcome == null || outcome.stale()) {
                continue;
            }
            afterCommit(current, outcome);
            return;
        }
    }

    // 잠금 밖 — next_window 부터 연속으로 끝난 창을 분할·임베딩
    private Prepared prepare(GenerationChunking chunking) {
        List<PreparedWindow> prepared = new ArrayList<>();
        long[] nanos = new long[2];
        // 자르는 중(창 수 NULL)이면 있는 창까지만
        int total = chunking.windowsTotal() == null ? Integer.MAX_VALUE : chunking.windowsTotal();
        for (int index = chunking.nextWindow(); index < total && prepared.size() < windowsPerTx; index++) {
            GenerationWindow window = windows.findByIndex(chunking.jobId(), chunking.fileId(), index).orElse(null);
            if (window == null || !window.finished()) {
                break;
            }
            prepared.add(prepare(window, nanos));
        }
        return new Prepared(prepared, nanos[0], nanos[1]);
    }

    // nanos[0] += 문장 분할, nanos[1] += 임베딩(리미터 대기 포함 벽시계)
    private PreparedWindow prepare(GenerationWindow window, long[] nanos) {
        if (window.status() != GenerationWindow.Status.DONE || window.text() == null || window.text().isBlank()) {
            return new PreparedWindow(window.windowIndex(), List.of(), List.of());
        }
        long start = System.nanoTime();
        List<Fragment> fragments = splitter.split(List.of(Chunk.of(window.text())));
        long split = System.nanoTime();
        List<float[]> vectors = fragments.isEmpty() ? List.of()
                : embeddingClient.embedAll(fragments.stream().map(Fragment::text).toList());
        nanos[0] += split - start;
        nanos[1] += System.nanoTime() - split;
        return new PreparedWindow(window.windowIndex(), fragments, vectors);
    }

    private void phase(String name, long nanos) {
        Timer.builder("quiz.generation.chunking.phase").tag("phase", name)
                .description("청킹 한 번의 단계별 시간 — split·embed 는 잠금 밖, lock_wait·detect·write 는 트랜잭션 안")
                .register(meterRegistry).record(nanos, TimeUnit.NANOSECONDS);
    }

    // 잠금 안 — 판정·청크 삽입·커서 전진
    private Outcome apply(String jobId, String fileId, int expectedNext, List<PreparedWindow> prepared,
                          Prepared ready) {
        long lockStart = System.nanoTime();
        GenerationChunking locked = chunkings.lock(jobId, fileId).orElse(null);
        long lockWait = System.nanoTime() - lockStart;
        phase("lock_wait", lockWait);
        if (locked == null || !locked.acceptsWindows()) {
            return Outcome.NONE;
        }
        if (locked.nextWindow() != expectedNext) {
            return Outcome.STALE;
        }
        long detectStart = System.nanoTime();
        StreamingChunkingState state = locked.stateJson() == null ? detector.initialState()
                : StreamingChunkingState.fromJson(locked.stateJson());
        List<EmittedSegment> emitted = new ArrayList<>();
        int sentencesAdded = 0;
        for (PreparedWindow window : prepared) {
            IncrementalBoundaryDetector.Step step = detector.accept(state, window.index(), window.fragments(),
                    window.vectors());
            state = step.state();
            emitted.addAll(step.emitted());
            sentencesAdded += window.fragments().size();
        }
        int nextWindow = locked.nextWindow() + prepared.size();
        // 창 수를 모르면(자르는 중) 마지막이 아니다
        boolean last = locked.windowsTotal() != null && nextWindow >= locked.windowsTotal();
        if (last) {
            IncrementalBoundaryDetector.Step finished = detector.finish(state);
            state = finished.state();
            emitted.addAll(finished.emitted());
        }
        long detect = System.nanoTime() - detectStart;
        phase("detect", detect);
        long writeStart = System.nanoTime();
        List<GenerationChunk> rows = emitted.stream().map(segment -> toChunk(jobId, fileId, segment)).toList();
        chunks.insertAll(rows);
        boolean empty = last && state.received() == 0;
        chunkings.advance(locked.id(), locked.nextWindow(), nextWindow, state.toJson(), rows.size(), sentencesAdded,
                nextStatus(locked, last));
        boolean allChunksDone = last && !empty && chunkings.markAllChunksDone(locked.id());
        long write = System.nanoTime() - writeStart;
        phase("write", write);
        DistributionSummary.builder("quiz.generation.chunking.sentences").description("청킹 한 번에 받은 문장 수")
                .register(meterRegistry).record(sentencesAdded);
        log.info("큐 청킹 [windows={}~{}, chunks={}, last={}, sentences={}, splitMs={}, embedMs={}, lockWaitMs={}, "
                        + "detectMs={}, writeMs={}]", locked.nextWindow(), nextWindow - 1, rows.size(), last, sentencesAdded,
                ms(ready.splitNanos()), ms(ready.embedNanos()), ms(lockWait), ms(detect), ms(write));
        return new Outcome(false, rows.stream().map(GenerationChunk::id).toList(), empty, allChunksDone);
    }

    // 자르는 중(PREPARING)이면 그대로 — 자르기 끝(finishSlicing)이 창 수를 정하며 CHUNKING 으로 넘긴다
    private static GenerationChunking.Status nextStatus(GenerationChunking locked, boolean last) {
        if (last) {
            return GenerationChunking.Status.CHUNKED;
        }
        return locked.status() == GenerationChunking.Status.PREPARING ? GenerationChunking.Status.PREPARING
                : GenerationChunking.Status.CHUNKING;
    }

    private void afterCommit(GenerationChunking chunking, Outcome outcome) {
        // 개념 큐에는 이 퀴즈 생성 작업의 청크를 하나만 세운다 — 개념 워커가 꺼낼 때 다음 청크가 선다(FairReleaser)
        if (!outcome.chunkIds().isEmpty()) {
            releaser.releaseQuietly(Stage.CONCEPT, chunking.jobId());
        }
        if (outcome.empty()) {
            boolean transcribed = windows.findByIndex(chunking.jobId(), chunking.fileId(), 0)
                    .map(window -> window.s3Key() != null).orElse(false);
            QuizGenerationFailureCode code = transcribed ? QuizGenerationFailureCode.TRANSCRIPTION_EMPTY
                    : QuizGenerationFailureCode.EMPTY_CONTENT;
            fileCompletion.fail(chunking.jobId(), chunking.fileId(), code,
                    transcribed ? "자료에서 글자를 읽지 못했습니다." : "자료에 내용이 없습니다.");
        }
        // 마지막 창 시점에 모든 청크가 이미 끝났으면 파일 마무리(안전장치 — finish 는 문장이 있으면 청크를 하나 이상 낸다)
        if (outcome.allChunksDone()) {
            fileCompletion.complete(chunking.jobId(), chunking.fileId());
        }
        // 이어서 처리할 창은 임대를 푼 뒤 releaseAndRecheck 가 자기 신호로 낸다 — 풀기 전에 내면 그 신호가 임대에 막혀 버려진다
    }

    private static GenerationChunk toChunk(String jobId, String fileId, EmittedSegment segment) {
        String text = String.join(SENTENCE_JOIN, segment.sentences().stream().map(Fragment::text).toList());
        try {
            return GenerationChunk.pending(UUID.randomUUID().toString(), jobId, fileId, segment.seq(), text,
                    MAPPER.writeValueAsString(segment.sentences()));
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("청크 문장 직렬화 실패", e);
        }
    }

    private static long ms(long nanos) {
        return TimeUnit.NANOSECONDS.toMillis(nanos);
    }

    private record Prepared(List<PreparedWindow> windows, long splitNanos, long embedNanos) {
    }

    private record PreparedWindow(int index, List<Fragment> fragments, List<float[]> vectors) {
    }

    // stale = 잠근 뒤 커서가 바뀌어 미리 한 임베딩을 버린다. allChunksDone = 마지막 창 처리 시점에 모든 청크가 이미 끝났다
    private record Outcome(boolean stale, List<String> chunkIds, boolean empty, boolean allChunksDone) {

        static final Outcome NONE = new Outcome(false, List.of(), false, false);
        static final Outcome STALE = new Outcome(true, List.of(), false, false);
    }
}
