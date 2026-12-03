package kr.moondeuk.api.review.generation.queue.application;

import kr.moondeuk.api.review.generation.queue.repository.FairReleaseRepository;
import java.time.Instant;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.PlatformTransactionManager;

import kr.moondeuk.api.review.generation.domain.QuizGenerationFailureCode;
import kr.moondeuk.api.review.generation.domain.sentence.FragmentSplitter;
import kr.moondeuk.api.review.generation.domain.sentence.FragmentSplitter.Fragment;
import kr.moondeuk.api.review.generation.domain.sentence.StreamingBoundaryDetector;
import kr.moondeuk.api.review.generation.domain.sentence.StreamingPlan;
import kr.moondeuk.api.review.generation.domain.sentence.WindowDistances;
import kr.moondeuk.api.review.generation.infrastructure.ai.EmbeddingClient;
import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.chunk.Chunk;
import kr.moondeuk.api.review.generation.queue.domain.GenerationChunk;
import kr.moondeuk.api.review.generation.queue.domain.GenerationChunking;
import kr.moondeuk.api.review.generation.queue.domain.GenerationWindow;
import kr.moondeuk.api.review.generation.queue.repository.GenerationChunkRepository;
import kr.moondeuk.api.review.generation.queue.repository.GenerationChunkingRepository;
import kr.moondeuk.api.review.generation.queue.repository.GenerationWindowRepository;
import kr.moondeuk.api.shared.infrastructure.queue.InMemoryTaskQueue;
import kr.moondeuk.api.shared.infrastructure.queue.QueueProperties;
import kr.moondeuk.api.shared.infrastructure.queue.TaskEnvelope;
import kr.moondeuk.api.shared.infrastructure.queue.TaskQueue;
import kr.moondeuk.api.support.AbstractPersistenceTest;

// ② 청킹(DEV-694) — chunk-input 은 창 번호 없는 깨우기 신호다. 순서가 안 맞으면 되돌리지 않고 바로 ACK 하고(SQS 는 되돌림도
// 수신 횟수로 세어 멀쩡한 창이 DLQ 로 간다), 잠근 파일 행의 next_window 부터 연속으로 끝난 창을 이어서 처리한다.
// 청크 경계는 문서 전체를 한 번에 판정한 streaming 배치 결과와 같아야 한다.
class ChunkInputWorkerTest extends AbstractPersistenceTest {

    @Autowired
    FairReleaseRepository fairRelease;

    @Autowired
    GenerationChunkingRepository chunkings;

    @Autowired
    GenerationWindowRepository windows;

    @Autowired
    GenerationChunkRepository chunks;

    @Autowired
    PlatformTransactionManager transactionManager;

    final FileCompletion fileCompletion = mock(FileCompletion.class);
    final InMemoryTaskQueue queue = InMemoryTaskQueue.manual();
    final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    final List<String> embedded = new ArrayList<>();
    // "임베딩실패" 문장이 몇 번 더 실패할지 — 기본은 늘 실패, 테스트가 유한한 수로 바꾸면 그만큼 실패한 뒤 성공한다
    final AtomicInteger embeddingFailuresLeft = new AtomicInteger(Integer.MAX_VALUE);

    // 문장 텍스트로 정해지는 8차원 벡터 — 같은 문장은 같은 벡터(재임베딩 결정성), 실패 주입 가능
    final EmbeddingClient embeddings = text -> {
        embedded.add(text);
        if (text.contains("임베딩실패") && embeddingFailuresLeft.getAndDecrement() > 0) {
            throw new IllegalStateException("임베딩 실패");
        }
        Random random = new Random(text.hashCode());
        float[] v = new float[8];
        for (int d = 0; d < v.length; d++) {
            v[d] = (float) random.nextGaussian();
        }
        return v;
    };

    private static final String[] WINDOW_TEXTS = {windowText("세포", 0), windowText("핵", 1), windowText("효소", 2)};

    // 창 하나 ≈ 문장 10개 × 300자 — 상한 5,000자라 문서 하나가 청크 여러 개가 된다
    private static String windowText(String topic, int window) {
        StringBuilder text = new StringBuilder("<<<PAGE " + (window * 5 + 1) + ">>>\n");
        for (int i = 0; i < 10; i++) {
            text.append(topic).append(" 문장 ").append(window).append('-').append(i).append(' ')
                    .append("가".repeat(290)).append(". ");
        }
        return text.toString().strip();
    }

    @BeforeEach
    void setUp() {
        chunkings.insert(GenerationChunking.preparing("c-1", "job-1", "file-1"));
        chunkings.startWindows("c-1", 3, GenerationChunking.Status.TRANSCRIBING);
        List<GenerationWindow> rows = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            rows.add(GenerationWindow.pending("w-" + i, "job-1", "file-1", i, i * 5 + 1, i * 5 + 5, "k" + i));
        }
        windows.insertAll(rows);
    }

    private ChunkInputWorker worker(int windowsPerTx) {
        return worker(windowsPerTx, queue);
    }

    private ChunkInputWorker worker(int windowsPerTx, TaskQueue taskQueue) {
        QueueProperties properties = new QueueProperties(QueueProperties.Transport.MEMORY, 20, Map.of(
                GenerationQueues.CHUNK_INPUT, new QueueProperties.Spec("", 2, Duration.ofSeconds(300), 3)));
        return new ChunkInputWorker(chunkings, windows, chunks, embeddings, QueueTestSupport.settings(), fileCompletion,
                taskQueue, properties, transactionManager, windowsPerTx, registry,
                QueueTestSupport.releaser(fairRelease, taskQueue, 0));
    }

    private static TaskEnvelope signal(int receiveCount) {
        return new TaskEnvelope(GenerationQueues.CHUNK_INPUT, "m-1", QueueMessage.ofFile("job-1", "file-1").toJson(),
                receiveCount);
    }

    private void done(int window) {
        windows.markDone("w-" + window, WINDOW_TEXTS[window], 10L);
    }

    // 기준(oracle) — 끝난 창을 문서 전체로 한 번에 판정한 streaming 배치 결과의 청크 텍스트
    private List<String> batchChunkTexts(boolean... failedWindows) {
        FragmentSplitter splitter = new FragmentSplitter(FragmentSplitter.Unit.SENTENCE, 20);
        List<Fragment> sentences = new ArrayList<>();
        List<Integer> arrivals = new ArrayList<>();
        for (int w = 0; w < WINDOW_TEXTS.length; w++) {
            if (failedWindows.length > w && failedWindows[w]) {
                continue;
            }
            for (Fragment fragment : splitter.split(List.of(Chunk.of(WINDOW_TEXTS[w])))) {
                sentences.add(fragment);
                arrivals.add(w);
            }
        }
        List<float[]> vectors = sentences.stream().map(f -> embeddings.embed(f.text())).toList();
        StreamingPlan plan = new StreamingBoundaryDetector(5000, 500, 0, 5000).detect(
                sentences.stream().map(Fragment::chars).toList(), WindowDistances.compute(vectors, 1), arrivals);
        return plan.segments().stream()
                .map(seg -> String.join("\n", sentences.subList(seg[0], seg[1]).stream().map(Fragment::text).toList()))
                .toList();
    }

    private List<String> savedChunkTexts() {
        return chunks.findAllByFile("job-1", "file-1").stream().map(GenerationChunk::text).toList();
    }

    @Nested
    class 계측 {

        // 청킹 한 번을 단계별로 잰다(DEV-695) — 어느 단계가 끝부분 병목인지 숫자로 가르려고
        @Test
        void 청킹_한_번의_분할_임베딩_잠금_대기_판정_저장_시간을_단계별로_남긴다() {
            // given
            done(0);
            done(1);

            // when
            worker(4).handle(signal(1));

            // then
            for (String phase : new String[] {"split", "embed", "lock_wait", "detect", "write"}) {
                assertThat(registry.get("quiz.generation.chunking.phase").tag("phase", phase).timer().count())
                        .as(phase).isEqualTo(1);
            }
            assertThat(registry.get("quiz.generation.chunking.sentences").summary().totalAmount()).isEqualTo(20);
        }

        @Test
        void 처리할_창이_없는_신호는_단계_시간을_남기지_않는다() {
            // given — 창 1 만 끝났다
            done(1);

            // when
            worker(4).handle(signal(1));

            // then
            assertThat(registry.find("quiz.generation.chunking.phase").timers()).isEmpty();
        }
    }

    @Nested
    class 임대 {

        // 같은 파일 신호가 여러 워커에 동시에 잡혀도 임베딩은 한 번 — L3_125 실측 Titan 호출 47% 중복 (DEV-695)
        @Test
        void 다른_워커가_이_파일을_청킹_중이면_임베딩하지_않고_바로_끝낸다() {
            // given
            done(0);
            chunkings.tryLease("c-1", Instant.now(), Instant.now().plusSeconds(300));

            // when
            worker(4).handle(signal(1));

            // then
            assertThat(embedded).isEmpty();
            assertThat(chunkings.find("job-1", "file-1").orElseThrow().nextWindow()).isZero();
        }

        @Test
        void 처리를_마치면_임대를_풀고_이어서_처리할_창이_있으면_자기_신호를_낸다() {
            // given — 한 번에 창 1 개씩
            done(0);
            done(1);

            // when
            worker(1).handle(signal(1));

            // then
            assertThat(chunkings.find("job-1", "file-1").orElseThrow().nextWindow()).isEqualTo(1);
            assertThat(queue.pending(GenerationQueues.CHUNK_INPUT)).hasSize(1);
            assertThat(chunkings.tryLease("c-1", Instant.now(), Instant.now().plusSeconds(300))).isTrue();
        }

        @Test
        void 임베딩이_실패해도_임대를_푼다() {
            // given
            windows.markDone("w-0", "임베딩실패 문장이다. " + "가".repeat(40) + ".", 10L);

            // when & then
            assertThatThrownBy(() -> worker(4).handle(signal(1))).isInstanceOf(IllegalStateException.class);
            assertThat(chunkings.tryLease("c-1", Instant.now(), Instant.now().plusSeconds(300))).isTrue();
        }
    }

    @Nested
    class 순서_대기 {

        @Test
        void 앞_창이_아직이면_되돌리지_않고_바로_끝내며_아무것도_소비하지_않는다() {
            // given — 창 1 이 먼저 끝났다
            done(1);

            // when
            worker(4).handle(signal(1));

            // then
            GenerationChunking chunking = chunkings.find("job-1", "file-1").orElseThrow();
            assertThat(chunking.nextWindow()).isZero();
            assertThat(chunks.findAllByFile("job-1", "file-1")).isEmpty();
            assertThat(queue.pending(GenerationQueues.CONCEPT)).isEmpty();
            assertThat(embedded).isEmpty();
        }

        @Test
        void 앞_창이_끝나면_그_신호_하나로_이미_끝난_뒤_창까지_이어서_처리한다() {
            // given
            done(1);
            worker(4).handle(signal(1));
            done(0);

            // when
            worker(4).handle(signal(1));

            // then
            GenerationChunking chunking = chunkings.find("job-1", "file-1").orElseThrow();
            assertThat(chunking.nextWindow()).isEqualTo(2);
            assertThat(chunking.status()).isEqualTo(GenerationChunking.Status.CHUNKING);
            assertThat(chunking.stateJson()).isNotBlank();
            List<GenerationChunk> saved = chunks.findAllByFile("job-1", "file-1");
            assertThat(chunking.chunksTotal()).isEqualTo(saved.size());
            assertThat(queue.pending(GenerationQueues.CONCEPT)).extracting(QueueMessage::fromJson)
                    .extracting(QueueMessage::unitId)
                    .containsExactlyElementsOf(saved.stream().map(GenerationChunk::id).toList());
        }
    }

    // DEV-702: 자르는 동안(PREPARING·창 수 NULL)에도 끝난 창부터 소비한다 — 창 수를 모르니 마지막으로 보지 않는다.
    // 다 소비한 뒤에 자르기가 끝나면(finishSlicing) 처리할 창이 없어도 신호 하나로 남은 구간을 내보낸다
    @Nested
    class 자르는_중 {

        @Autowired
        org.springframework.jdbc.core.JdbcTemplate jdbc;

        @BeforeEach
        void slicing() {
            jdbc.update("UPDATE generation_chunking SET status = 'PREPARING', windows_total = NULL "
                    + "WHERE chunking_id = 'c-1'");
        }

        @Test
        void 끝난_창을_소비하되_마지막으로_보지_않고_준비_중을_유지한다() {
            // given
            done(0);
            done(1);
            done(2);

            // when
            worker(4).handle(signal(1));

            // then
            GenerationChunking chunking = chunkings.find("job-1", "file-1").orElseThrow();
            assertThat(chunking.status()).isEqualTo(GenerationChunking.Status.PREPARING);
            assertThat(chunking.nextWindow()).isEqualTo(3);
            assertThat(chunking.windowsTotal()).isNull();
            assertThat(savedChunkTexts()).hasSizeLessThan(batchChunkTexts().size());
        }

        @Test
        void 다_소비한_뒤_자르기가_끝나면_신호_하나로_남은_구간을_내보내고_CHUNKED_다() {
            // given
            done(0);
            done(1);
            done(2);
            worker(4).handle(signal(1));
            chunkings.finishSlicing("c-1", 3);

            // when
            worker(4).handle(signal(1));

            // then
            GenerationChunking chunking = chunkings.find("job-1", "file-1").orElseThrow();
            assertThat(chunking.status()).isEqualTo(GenerationChunking.Status.CHUNKED);
            assertThat(chunking.nextWindow()).isEqualTo(3);
            assertThat(savedChunkTexts()).containsExactlyElementsOf(batchChunkTexts());
            assertThat(chunking.chunksTotal()).isEqualTo(savedChunkTexts().size());
        }

        @Test
        void 자르기가_끝나기_전에_받은_창과_뒤에_받은_창을_이어도_청크는_한_번에_받은_것과_같다() {
            // given
            done(0);
            worker(4).handle(signal(1));
            chunkings.finishSlicing("c-1", 3);
            done(1);
            done(2);

            // when
            worker(4).handle(signal(1));

            // then
            assertThat(chunkings.find("job-1", "file-1").orElseThrow().status())
                    .isEqualTo(GenerationChunking.Status.CHUNKED);
            assertThat(savedChunkTexts()).containsExactlyElementsOf(batchChunkTexts());
        }

        @Test
        void 창이_하나도_없이_자르기가_끝나면_파일을_실패시킨다() {
            // given — 창 0개 PDF
            jdbc.update("DELETE FROM generation_window WHERE job_id = 'job-1'");
            chunkings.finishSlicing("c-1", 0);

            // when
            worker(4).handle(signal(1));

            // then
            assertThat(chunkings.find("job-1", "file-1").orElseThrow().status())
                    .isEqualTo(GenerationChunking.Status.CHUNKED);
            verify(fileCompletion).fail(eq("job-1"), eq("file-1"), any(), any());
        }
    }

    @Nested
    class 마지막_창 {

        @Test
        void 마지막_창을_소비하면_남은_구간을_내보내고_CHUNKED_이며_청크는_배치_판정과_같다() {
            // given
            done(0);
            done(1);
            done(2);

            // when
            worker(4).handle(signal(1));

            // then
            GenerationChunking chunking = chunkings.find("job-1", "file-1").orElseThrow();
            assertThat(chunking.status()).isEqualTo(GenerationChunking.Status.CHUNKED);
            assertThat(chunking.nextWindow()).isEqualTo(3);
            assertThat(savedChunkTexts()).hasSizeGreaterThan(1).containsExactlyElementsOf(batchChunkTexts());
            assertThat(chunks.findAllByFile("job-1", "file-1")).extracting(GenerationChunk::seq)
                    .containsExactlyElementsOf(java.util.stream.IntStream.rangeClosed(1, savedChunkTexts().size())
                            .boxed().toList());
            assertThat(chunking.chunksTotal()).isEqualTo(savedChunkTexts().size());
        }

        @Test
        void 창을_나눠_받아도_청크는_한_번에_받은_것과_같다() {
            // given
            done(0);
            worker(4).handle(signal(1));
            done(1);
            worker(4).handle(signal(1));
            done(2);

            // when
            worker(4).handle(signal(1));

            // then
            assertThat(savedChunkTexts()).containsExactlyElementsOf(batchChunkTexts());
        }

        @Test
        void 문장마다_쪽_라벨과_도착_창이_청크_문장_목록에_남는다() {
            // given
            done(0);
            done(1);
            done(2);

            // when
            worker(4).handle(signal(1));

            // then
            GenerationChunk first = chunks.findAllByFile("job-1", "file-1").get(0);
            assertThat(first.sentencesJson()).contains("\"pageLabel\":\"p1\"").contains("\"chunkIndex\":0");
        }
    }

    @Nested
    class 창_상한 {

        @Test
        void 한_번에_처리하는_창_수를_넘으면_자기_신호를_다시_내고_이어서_끝낸다() {
            // given
            done(0);
            done(1);
            done(2);
            ChunkInputWorker worker = worker(2);
            queue.register(GenerationQueues.CHUNK_INPUT, worker::handle);

            // when
            worker.handle(signal(1));

            // then
            assertThat(chunkings.find("job-1", "file-1").orElseThrow().nextWindow()).isEqualTo(2);
            assertThat(queue.pending(GenerationQueues.CHUNK_INPUT)).hasSize(1);
            queue.drain(GenerationQueues.CHUNK_INPUT);
            assertThat(chunkings.find("job-1", "file-1").orElseThrow().status())
                    .isEqualTo(GenerationChunking.Status.CHUNKED);
            assertThat(savedChunkTexts()).containsExactlyElementsOf(batchChunkTexts());
        }
    }

    @Nested
    class 빈_창 {

        @Test
        void 실패한_창은_빈_창으로_넘기고_나머지로_청킹한다() {
            // given
            done(0);
            windows.markFailed("w-1", "전사 실패");
            done(2);

            // when
            worker(4).handle(signal(1));

            // then
            assertThat(chunkings.find("job-1", "file-1").orElseThrow().status())
                    .isEqualTo(GenerationChunking.Status.CHUNKED);
            assertThat(savedChunkTexts()).containsExactlyElementsOf(batchChunkTexts(false, true, false));
        }

        @Test
        void 모든_창이_비면_전사_결과_없음으로_파일을_실패시킨다() {
            // given
            windows.markFailed("w-0", "전사 실패");
            windows.markDone("w-1", "   ", 10L);
            windows.markFailed("w-2", "전사 실패");

            // when
            worker(4).handle(signal(1));

            // then
            assertThat(chunks.findAllByFile("job-1", "file-1")).isEmpty();
            verify(fileCompletion).fail(eq("job-1"), eq("file-1"), eq(QuizGenerationFailureCode.TRANSCRIPTION_EMPTY),
                    any());
        }
    }

    // DEV-705: 실패 수는 "연속" 실패다. 성공(커서 전진)이 0 으로 되돌리므로 긴 문서에 흩어진 일시 오류는 파일을 실패시키지 않고,
    // 커밋 뒤 SQS 발행 실패는 청킹 실패가 아니라(정체 감시가 PENDING 청크를 다시 낸다) 수에 넣지 않는다
    @Nested
    class 연속_실패 {

        private static final String FLAKY_TEXT = "임베딩실패 문장이다. " + "가".repeat(40) + ".";

        // 신호를 times 번 받아 모두 임베딩 실패로 던진다 — 몇 번 더 실패할지는 호출자가 embeddingFailuresLeft 로 정한다
        private void failTimes(int times) {
            for (int i = 0; i < times; i++) {
                assertThatThrownBy(() -> worker(4).handle(signal(1))).isInstanceOf(IllegalStateException.class);
            }
        }

        private int attempts() {
            return chunkings.find("job-1", "file-1").orElseThrow().chunkingAttempts();
        }

        @Test
        void 성공_사이에_흩어진_실패는_상한을_넘어도_파일을_실패시키지_않는다() {
            // given — 창 0 에서 4번 실패 뒤 성공, 창 1 에서 다시 4번 실패 뒤 성공(실패 합계 8, 연속은 4)
            windows.markDone("w-0", FLAKY_TEXT, 10L);
            embeddingFailuresLeft.set(ChunkInputWorker.MAX_CHUNKING_ATTEMPTS - 1);
            failTimes(ChunkInputWorker.MAX_CHUNKING_ATTEMPTS - 1);
            worker(4).handle(signal(1));
            int afterFirstSuccess = attempts();
            windows.markDone("w-1", FLAKY_TEXT, 10L);
            embeddingFailuresLeft.set(ChunkInputWorker.MAX_CHUNKING_ATTEMPTS - 1);
            failTimes(ChunkInputWorker.MAX_CHUNKING_ATTEMPTS - 1);

            // when
            worker(4).handle(signal(1));

            // then
            assertThat(afterFirstSuccess).isZero();
            assertThat(attempts()).isZero();
            assertThat(chunkings.find("job-1", "file-1").orElseThrow().nextWindow()).isEqualTo(2);
            verify(fileCompletion, never()).fail(any(), any(), any(), any());
        }

        @Test
        void 연속으로_상한만큼_실패하면_파일을_실패시킨다() {
            // given — 임베딩이 5번 연속 실패한다
            windows.markDone("w-0", FLAKY_TEXT, 10L);
            embeddingFailuresLeft.set(ChunkInputWorker.MAX_CHUNKING_ATTEMPTS);
            failTimes(ChunkInputWorker.MAX_CHUNKING_ATTEMPTS - 1);

            // when — 5번째 실패는 던지지 않고 파일 실패로 끝낸다
            worker(4).handle(signal(1));

            // then
            assertThat(attempts()).isEqualTo(ChunkInputWorker.MAX_CHUNKING_ATTEMPTS);
            verify(fileCompletion).fail(eq("job-1"), eq("file-1"), eq(QuizGenerationFailureCode.UNKNOWN), any());
        }

        @Test
        void 커밋_뒤_발행이_실패해도_청크는_남고_실패_수에_넣지_않으며_던지지_않는다() {
            // given
            done(0);
            done(1);
            done(2);
            TaskQueue failing = mock(TaskQueue.class);
            doThrow(new IllegalStateException("SQS 발행 실패")).when(failing).publish(any(), any());

            // when
            worker(4, failing).handle(signal(1));

            // then
            GenerationChunking chunking = chunkings.find("job-1", "file-1").orElseThrow();
            assertThat(chunking.status()).isEqualTo(GenerationChunking.Status.CHUNKED);
            assertThat(chunking.chunkingAttempts()).isZero();
            assertThat(savedChunkTexts()).containsExactlyElementsOf(batchChunkTexts());
            verify(fileCompletion, never()).fail(any(), any(), any(), any());
        }
    }

    @Nested
    class 실패와_무시 {

        @Test
        void 임베딩이_실패하면_던지고_커서와_청크는_그대로다() {
            // given
            windows.markDone("w-0", "임베딩실패 문장이다. " + "가".repeat(30) + ".", 10L);

            // when & then
            assertThatThrownBy(() -> worker(4).handle(signal(1))).isInstanceOf(IllegalStateException.class);
            assertThat(chunkings.find("job-1", "file-1").orElseThrow().nextWindow()).isZero();
            assertThat(chunks.findAllByFile("job-1", "file-1")).isEmpty();
            verify(fileCompletion, never()).fail(any(), any(), any(), any());
        }

        @Test
        void 청킹을_더_받지_않는_파일이면_아무것도_하지_않는다() {
            // given
            chunkings.markFailed("c-1", "UNKNOWN", "취소");
            done(0);

            // when
            worker(4).handle(signal(1));

            // then
            assertThat(embedded).isEmpty();
            assertThat(chunks.findAllByFile("job-1", "file-1")).isEmpty();
        }
    }
}
