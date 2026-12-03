package kr.moondeuk.api.review.generation.queue.application;

import kr.moondeuk.api.review.generation.queue.repository.FairReleaseRepository;
import kr.moondeuk.api.review.generation.queue.repository.FairReleaseRepository.Stage;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jpa.test.autoconfigure.TestEntityManager;
import org.springframework.transaction.PlatformTransactionManager;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import kr.moondeuk.api.review.generation.domain.QuizGenerationFailureCode;
import kr.moondeuk.api.review.generation.queue.domain.GenerationBatch;
import kr.moondeuk.api.review.generation.queue.domain.GenerationChunk;
import kr.moondeuk.api.review.generation.queue.domain.GenerationChunking;
import kr.moondeuk.api.review.generation.queue.domain.GenerationWindow;
import kr.moondeuk.api.review.generation.queue.repository.GenerationBatchRepository;
import kr.moondeuk.api.review.generation.queue.repository.GenerationChunkRepository;
import kr.moondeuk.api.review.generation.queue.repository.GenerationChunkingRepository;
import kr.moondeuk.api.review.generation.queue.repository.GenerationWindowRepository;
import kr.moondeuk.api.review.generation.queue.repository.QueueSweepRepository;
import kr.moondeuk.api.shared.infrastructure.queue.InMemoryTaskQueue;
import kr.moondeuk.api.support.AbstractPersistenceTest;

// 정체 감시(DEV-694) — 커밋 뒤 발행이 유실되거나 단위가 오래 멈추면 다음 단계 메시지를 다시 낸다. 5번 재발행해도 그대로면
// 그 단위를 실패로 흘려 카운터가 멈추지 않게 한다. 모든 청크가 끝났는데 마무리가 안 된 파일·잡은 마무리를 다시 부른다.
// 지금 시각을 1시간 뒤로 두어 방금 만든 행을 모두 "오래 멈춘" 행으로 본다.
class QueueJobSweeperTest extends AbstractPersistenceTest {

    @Autowired
    FairReleaseRepository fairRelease;

    @Autowired
    QueueSweepRepository sweep;

    @Autowired
    GenerationWindowRepository windows;

    @Autowired
    GenerationChunkingRepository chunkings;

    @Autowired
    GenerationChunkRepository chunks;

    @Autowired
    GenerationBatchRepository batches;

    @Autowired
    PlatformTransactionManager transactionManager;

    @Autowired
    TestEntityManager em;

    final InMemoryTaskQueue queue = InMemoryTaskQueue.manual();
    final FileCompletion fileCompletion = mock(FileCompletion.class);
    final JobCompletion jobCompletion = mock(JobCompletion.class);
    final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    QueueJobSweeper sweeper;

    // 컨테이너 DB 에는 다른 통합 테스트가 커밋한 큐 행이 남아 있을 수 있다 — 이 테스트 잡(job-1)의 메시지만 본다
    private List<QueueMessage> mine(String queueName) {
        return queue.pending(queueName).stream().map(QueueMessage::fromJson)
                .filter(message -> "job-1".equals(message.jobId())).toList();
    }

    @BeforeEach
    void setUp() {
        Clock later = Clock.fixed(Instant.now().plus(Duration.ofHours(1)), ZoneOffset.UTC);
        sweeper = new QueueJobSweeper(sweep, windows, chunkings, chunks, batches, new ChunkCompletion(chunkings, chunks),
                fileCompletion, jobCompletion, queue, transactionManager, later, new QueueMetrics(registry),
                QueueTestSupport.releaser(fairRelease, queue, 1), fairRelease);
        chunkings.insert(GenerationChunking.preparing("c-1", "job-1", "file-1"));
        // 런처가 파일 준비 큐에 세운 상태 — 큐 밖에서 기다리는 단위는 정체로 보지 않는다
        fairRelease.release(Stage.PREPARE, "job-1", 0);
    }

    @Nested
    class 재발행 {

        @Test
        void 준비가_멈춘_파일에_준비_메시지를_다시_낸다() {
            // when
            sweeper.sweep();

            // then
            assertThat(mine(GenerationQueues.PREPARE_FILE))
                    .containsExactly(QueueMessage.ofFile("job-1", "file-1"));
            assertThat(registry.get("quiz.generation.queue.republished").tag("stage", GenerationQueues.PREPARE_FILE)
                    .counter().count()).isGreaterThanOrEqualTo(1);
            assertThat(registry.find("quiz.generation.queue.jobs.active").gauge()).isNotNull();
        }

        @Test
        void 전사가_멈춘_창과_청킹이_멈춘_파일에_다음_단계_메시지를_낸다() {
            // given
            chunkings.startWindows("c-1", 1, GenerationChunking.Status.TRANSCRIBING);
            windows.insertAll(List.of(GenerationWindow.pending("w-0", "job-1", "file-1", 0, 1, 5, "k0")));
            fairRelease.release(Stage.TRANSCRIBE, "job-1", 0);

            // when
            sweeper.sweep();

            // then
            assertThat(mine(GenerationQueues.TRANSCRIBE_WINDOW))
                    .containsExactly(new QueueMessage("job-1", "file-1", "w-0"));
            assertThat(mine(GenerationQueues.CHUNK_INPUT)).hasSize(1);
        }

        @Test
        void 멈춘_청크와_묶음에_개념_생성_필터_메시지를_낸다() {
            // given
            chunks.insertAll(List.of(GenerationChunk.pending("ch-1", "job-1", "file-1", 1, "t", "[]"),
                    GenerationChunk.pending("ch-2", "job-1", "file-1", 2, "t", "[]")));
            chunks.markConcepted("ch-2", "주제", null, "FACT", null, 2);
            batches.insertAll(List.of(GenerationBatch.pending("b-1", "ch-2", "job-1", "file-1", 0, "[]"),
                    GenerationBatch.pending("b-2", "ch-2", "job-1", "file-1", 1, "[]")));
            batches.markGenerated("b-2", "[]", 0);
            // 만든 쪽이 각 큐에 세운 상태
            for (Stage stage : new Stage[] {Stage.CONCEPT, Stage.GENERATE, Stage.FILTER}) {
                fairRelease.release(stage, "job-1", 0);
            }

            // when
            sweeper.sweep();

            // then
            assertThat(mine(GenerationQueues.CONCEPT))
                    .extracting(QueueMessage::unitId).containsExactly("ch-1");
            assertThat(mine(GenerationQueues.GENERATE))
                    .extracting(QueueMessage::unitId).containsExactly("b-1");
            assertThat(mine(GenerationQueues.FILTER))
                    .extracting(QueueMessage::unitId).containsExactly("b-2");
        }
    }

    @Nested
    class 창_내보내기 {

        @Test
        void 큐_밖에서_기다리는_창은_정체로_보지_않아_다시_내지도_실패로_흘리지도_않는다() {
            // given — w-0 만 큐에 서 있고 w-1 은 차례를 기다린다
            chunkings.startWindows("c-1", 2, GenerationChunking.Status.TRANSCRIBING);
            windows.insertAll(List.of(GenerationWindow.pending("w-0", "job-1", "file-1", 0, 1, 5, "k0"),
                    GenerationWindow.pending("w-1", "job-1", "file-1", 1, 6, 10, "k1")));
            fairRelease.release(Stage.TRANSCRIBE, "job-1", 1);

            // when
            for (int i = 0; i < QueueJobSweeper.MAX_REPUBLISH + 1; i++) {
                sweeper.sweep();
            }

            // then — 멈춘 w-0 만 다시 내다 빈 창으로 넘기고, w-0 이 끝나 자리가 나자 w-1 을 세운다
            assertThat(windows.findById("w-0").orElseThrow().status()).isEqualTo(GenerationWindow.Status.FAILED);
            assertThat(windows.findById("w-1").orElseThrow().status()).isEqualTo(GenerationWindow.Status.PENDING);
            assertThat(mine(GenerationQueues.TRANSCRIBE_WINDOW)).extracting(QueueMessage::unitId)
                    .containsExactly("w-0", "w-0", "w-0", "w-0", "w-0", "w-1");
        }

        @Test
        void 워커가_창을_꺼내고_다음_창을_세우기_전에_죽었으면_다음_창을_세운다() {
            // given — w-0 은 꺼냈는데 w-1 이 큐 밖에 그대로다
            chunkings.startWindows("c-1", 2, GenerationChunking.Status.TRANSCRIBING);
            windows.insertAll(List.of(GenerationWindow.pending("w-0", "job-1", "file-1", 0, 1, 5, "k0"),
                    GenerationWindow.pending("w-1", "job-1", "file-1", 1, 6, 10, "k1")));
            fairRelease.release(Stage.TRANSCRIBE, "job-1", 1);
            fairRelease.markStarted(Stage.TRANSCRIBE, "w-0");

            // when
            sweeper.sweep();

            // then
            assertThat(mine(GenerationQueues.TRANSCRIBE_WINDOW)).extracting(QueueMessage::unitId).contains("w-1");
            assertThat(windows.findById("w-1").orElseThrow().publishedAt()).isNotNull();
        }
    }

    @Nested
    class 끊긴_내보내기 {

        @Test
        void 개념_워커가_청크를_꺼내고_다음_청크를_세우기_전에_죽었으면_다음_청크를_세운다() {
            // given — ch-1 은 꺼냈는데 ch-2 가 큐 밖에 그대로다
            chunks.insertAll(List.of(GenerationChunk.pending("ch-1", "job-1", "file-1", 1, "t", "[]"),
                    GenerationChunk.pending("ch-2", "job-1", "file-1", 2, "t", "[]")));
            fairRelease.release(Stage.CONCEPT, "job-1", 1);
            fairRelease.markStarted(Stage.CONCEPT, "ch-1");

            // when
            sweeper.sweep();

            // then
            assertThat(mine(GenerationQueues.CONCEPT)).extracting(QueueMessage::unitId).contains("ch-2");
        }

        @Test
        void 큐_밖에서_기다리는_묶음은_정체로_보지_않아_실패로_흘리지_않는다() {
            // given — b-1 만 생성 큐에 서 있고 b-2 는 차례를 기다린다
            chunks.insertAll(List.of(GenerationChunk.pending("ch-1", "job-1", "file-1", 1, "t", "[]")));
            chunks.markConcepted("ch-1", "주제", null, "FACT", null, 2);
            batches.insertAll(List.of(GenerationBatch.pending("b-1", "ch-1", "job-1", "file-1", 0, "[]"),
                    GenerationBatch.pending("b-2", "ch-1", "job-1", "file-1", 1, "[]")));
            fairRelease.release(Stage.GENERATE, "job-1", 1);

            // when — 멈춘 b-1 을 다시 내다 포기할 때까지
            for (int i = 0; i < QueueJobSweeper.MAX_REPUBLISH + 1; i++) {
                sweeper.sweep();
            }

            // then — b-1 만 실패로 흘리고, 자리가 나자 b-2 를 세운다
            assertThat(batches.findById("b-1").orElseThrow().status()).isEqualTo(GenerationBatch.Status.FAILED);
            assertThat(batches.findById("b-2").orElseThrow().status()).isEqualTo(GenerationBatch.Status.PENDING);
            assertThat(mine(GenerationQueues.GENERATE)).extracting(QueueMessage::unitId).endsWith("b-2");
        }
    }

    @Nested
    class 큐_적체 {

        private QueueJobSweeper sweeperAt(Duration later) {
            return new QueueJobSweeper(sweep, windows, chunkings, chunks, batches, new ChunkCompletion(chunkings, chunks),
                    fileCompletion, jobCompletion, queue, transactionManager,
                    Clock.fixed(Instant.now().plus(later), ZoneOffset.UTC), new QueueMetrics(registry),
                QueueTestSupport.releaser(fairRelease, queue, 1), fairRelease);
        }

        @Test
        void 원래_큐에_차례를_기다리는_메시지가_있으면_정체_기준이_지나도_다시_내지_않는다() {
            // given — 창 50개를 전사 동시 4개로 처리하면 뒤쪽 창은 큐에서 6분 넘게 기다린다(2026-11-03 L3_250 실측)
            chunkings.startWindows("c-1", 1, GenerationChunking.Status.TRANSCRIBING);
            windows.insertAll(List.of(GenerationWindow.pending("w-0", "job-1", "file-1", 0, 1, 5, "k0")));
            fairRelease.release(Stage.TRANSCRIBE, "job-1", 0);
            queue.publish(GenerationQueues.TRANSCRIBE_WINDOW, new QueueMessage("job-other", "file-9", "w-9").toJson());

            // when
            sweeperAt(Duration.ofMinutes(10)).sweep();

            // then
            assertThat(mine(GenerationQueues.TRANSCRIBE_WINDOW)).isEmpty();
            assertThat(registry.find("quiz.generation.queue.republished").tag("stage", GenerationQueues.TRANSCRIBE_WINDOW)
                    .counter()).isNull();
        }

        @Test
        void 큐가_바빠도_상한보다_오래_멈춘_단위는_다시_낸다() {
            // given
            chunkings.startWindows("c-1", 1, GenerationChunking.Status.TRANSCRIBING);
            windows.insertAll(List.of(GenerationWindow.pending("w-0", "job-1", "file-1", 0, 1, 5, "k0")));
            fairRelease.release(Stage.TRANSCRIBE, "job-1", 0);
            queue.publish(GenerationQueues.TRANSCRIBE_WINDOW, new QueueMessage("job-other", "file-9", "w-9").toJson());

            // when
            sweeperAt(QueueJobSweeper.BUSY_QUEUE_THRESHOLD.plusMinutes(1)).sweep();

            // then
            assertThat(mine(GenerationQueues.TRANSCRIBE_WINDOW)).containsExactly(new QueueMessage("job-1", "file-1", "w-0"));
        }
    }

    @Nested
    class 포기 {

        @Test
        void 다섯_번_재발행해도_전사가_멈춘_창은_빈_창으로_넘긴다() {
            // given
            chunkings.startWindows("c-1", 1, GenerationChunking.Status.TRANSCRIBING);
            windows.insertAll(List.of(GenerationWindow.pending("w-0", "job-1", "file-1", 0, 1, 5, "k0")));
            fairRelease.release(Stage.TRANSCRIBE, "job-1", 0);

            // when
            for (int i = 0; i < QueueJobSweeper.MAX_REPUBLISH + 1; i++) {
                sweeper.sweep();
            }

            // then
            assertThat(windows.findById("w-0").orElseThrow().status()).isEqualTo(GenerationWindow.Status.FAILED);
            assertThat(chunkings.find("job-1", "file-1").orElseThrow().windowsFailed()).isEqualTo(1);
            assertThat(mine(GenerationQueues.TRANSCRIBE_WINDOW)).hasSize(QueueJobSweeper.MAX_REPUBLISH);
            assertThat(registry.get("quiz.generation.queue.republished").tag("stage", GenerationQueues.TRANSCRIBE_WINDOW)
                    .counter().count()).isGreaterThanOrEqualTo(QueueJobSweeper.MAX_REPUBLISH);
            assertThat(registry.get("quiz.generation.queue.stuck").tag("stage", GenerationQueues.TRANSCRIBE_WINDOW)
                    .counter().count()).isGreaterThanOrEqualTo(1);
        }

        @Test
        void 다섯_번_재발행해도_준비가_멈춘_파일은_실패로_끝낸다() {
            // when
            for (int i = 0; i < QueueJobSweeper.MAX_REPUBLISH + 1; i++) {
                sweeper.sweep();
            }

            // then
            verify(fileCompletion).fail(eq("job-1"), eq("file-1"), eq(QuizGenerationFailureCode.UNKNOWN), any());
        }

        // 스케줄러 스레드엔 워커의 MDC 가 없다 — 단위를 다루는 동안 잡·파일·단위 ID 를 MDC 에 두고 로그 문구에도 싣는다(DEV-705).
        // Loki 대시보드 정규식("정체 단위")이 그대로 잡히도록 기존 문구는 유지한다
        @Test
        void 포기_재발행_로그와_그_안의_호출에_잡_파일_ID_가_실린다() {
            // given
            List<String> mdcSeen = new ArrayList<>();
            doAnswer(invocation -> {
                mdcSeen.add(MDC.get("jobId") + "/" + MDC.get("fileId") + "/" + MDC.get("unitId"));
                return null;
            }).when(fileCompletion).fail(any(), any(), any(), any());
            MdcCapturingAppender appender = MdcCapturingAppender.attach(QueueJobSweeper.class);

            // when
            try {
                for (int i = 0; i < QueueJobSweeper.MAX_REPUBLISH + 1; i++) {
                    sweeper.sweep();
                }
            } finally {
                appender.detach();
            }

            // then — 컨테이너 DB 에 다른 테스트의 정체 행이 남아 있을 수 있어 이 테스트 잡(job-1)의 로그만 본다
            assertThat(mdcSeen).containsExactly("job-1/file-1/c-1");
            assertThat(MDC.get("jobId")).isNull();
            List<ILoggingEvent> mine = appender.events().stream()
                    .filter(event -> event.getFormattedMessage().contains("job=job-1")).toList();
            ILoggingEvent gaveUp = mine.stream()
                    .filter(event -> event.getFormattedMessage().startsWith("정체 단위 포기")).findFirst().orElseThrow();
            assertThat(gaveUp.getFormattedMessage()).contains("job=job-1", "file=file-1", "id=c-1");
            assertThat(gaveUp.getMDCPropertyMap()).containsEntry("jobId", "job-1").containsEntry("fileId", "file-1");
            assertThat(mine).filteredOn(event -> event.getFormattedMessage().startsWith("정체 단위 재발행"))
                    .hasSize(QueueJobSweeper.MAX_REPUBLISH)
                    .allSatisfy(event -> {
                        assertThat(event.getFormattedMessage()).contains("job=job-1", "file=file-1");
                        assertThat(event.getMDCPropertyMap()).containsEntry("jobId", "job-1");
                    });
        }
    }

    // ListAppender 는 MDC 를 나중에 읽는다(그때는 비어 있다) — 기록 시점에 고정한다
    static final class MdcCapturingAppender extends ListAppender<ILoggingEvent> {

        private final Logger logger;

        private MdcCapturingAppender(Logger logger) {
            this.logger = logger;
        }

        static MdcCapturingAppender attach(Class<?> type) {
            Logger logger = (Logger) LoggerFactory.getLogger(type);
            MdcCapturingAppender appender = new MdcCapturingAppender(logger);
            appender.start();
            logger.addAppender(appender);
            return appender;
        }

        @Override
        protected void append(ILoggingEvent event) {
            event.prepareForDeferredProcessing();
            super.append(event);
        }

        List<ILoggingEvent> events() {
            return list;
        }

        void detach() {
            logger.detachAppender(this);
        }
    }

    @Nested
    class 마무리 {

        @Test
        void 마무리를_다시_부를_때도_잡_파일_ID_를_MDC_에_둔다() {
            // given
            chunkings.startWindows("c-1", 1, GenerationChunking.Status.TRANSCRIBING);
            chunkings.advance("c-1", 0, 1, "{}", 0, 0, GenerationChunking.Status.CHUNKED);
            chunkings.markAllChunksDone("c-1");
            List<String> mdcSeen = new ArrayList<>();
            doAnswer(invocation -> {
                mdcSeen.add(MDC.get("jobId") + "/" + MDC.get("fileId"));
                return null;
            }).when(fileCompletion).complete(any(), any());

            // when
            sweeper.sweep();

            // then
            assertThat(mdcSeen).containsExactly("job-1/file-1");
            assertThat(MDC.get("jobId")).isNull();
        }

        @Test
        void 모든_청크가_끝났는데_마무리가_안_된_파일과_멈춘_마무리를_다시_부른다() {
            // given
            chunkings.startWindows("c-1", 1, GenerationChunking.Status.TRANSCRIBING);
            chunkings.advance("c-1", 0, 1, "{}", 0, 0, GenerationChunking.Status.CHUNKED);
            chunkings.markAllChunksDone("c-1");

            // when
            sweeper.sweep();

            // then
            verify(fileCompletion).complete("job-1", "file-1");
            verify(jobCompletion, never()).complete("job-1");
        }
    }
}
