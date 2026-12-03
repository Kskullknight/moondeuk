package kr.moondeuk.api.review.generation.queue.application;

import kr.moondeuk.api.review.generation.queue.repository.FairReleaseRepository;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import kr.moondeuk.api.review.generation.queue.repository.QueueJobRepository;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import java.time.Duration;
import java.util.ArrayDeque;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jpa.test.autoconfigure.TestEntityManager;
import org.springframework.transaction.PlatformTransactionManager;

import kr.moondeuk.api.content.repository.ContentRepository;
import kr.moondeuk.api.review.generation.domain.QuizGenerationJob;
import kr.moondeuk.api.review.generation.domain.staged.ChunkOutcome.GeneratedQuiz;
import kr.moondeuk.api.review.generation.queue.domain.GenerationBatch;
import kr.moondeuk.api.review.generation.queue.domain.GenerationChunk;
import kr.moondeuk.api.review.generation.queue.domain.GenerationChunking;
import kr.moondeuk.api.review.generation.queue.repository.GenerationBatchRepository;
import kr.moondeuk.api.review.generation.queue.repository.GenerationChunkRepository;
import kr.moondeuk.api.review.generation.queue.repository.GenerationChunkingRepository;
import kr.moondeuk.api.review.generation.repository.QuizGenerationJobRepository;
import kr.moondeuk.api.review.quiz.domain.Quiz;
import kr.moondeuk.api.review.quiz.domain.SourceType;
import kr.moondeuk.api.review.quiz.repository.GeneratingFolderRepository;
import kr.moondeuk.api.review.quiz.repository.QuizFolderRepository;
import kr.moondeuk.api.review.reviewcard.application.ReviewCardService;
import kr.moondeuk.api.review.reviewcard.repository.ReviewCardRepository;
import kr.moondeuk.api.shared.infrastructure.queue.InMemoryTaskQueue;
import kr.moondeuk.api.shared.infrastructure.queue.QueueProperties;
import kr.moondeuk.api.shared.infrastructure.queue.TaskEnvelope;
import kr.moondeuk.api.support.AbstractPersistenceTest;
import kr.moondeuk.api.support.FakeLlmClient;

// ⑤ 필터·공개(DEV-694) — 첫 문항이 사용자에게 보이는 단계. 묶음 문항을 필터해 유지 문항을 그 자리에서 폴더에 붙이고 복습 카드를 만든다.
// 묶음 DONE·문항 행·카드·청크/파일 카운터를 한 트랜잭션에 — 재전달되면 DONE 을 보고 아무것도 다시 붙이지 않는다.
class FilterWorkerTest extends AbstractPersistenceTest {

    @Autowired
    FairReleaseRepository fairRelease;

    @Autowired
    GenerationChunkingRepository chunkings;

    @Autowired
    GenerationChunkRepository chunks;

    @Autowired
    GenerationBatchRepository batches;

    @Autowired
    QuizGenerationJobRepository jobRepository;

    @Autowired
    QuizFolderRepository folderRepository;

    @Autowired
    GeneratingFolderRepository generatingFolders;

    @Autowired
    ContentRepository contents;

    @Autowired
    ReviewCardRepository cards;

    @Autowired
    PlatformTransactionManager transactionManager;

    @Autowired
    QueueJobRepository queueJobs;

    @Autowired
    TestEntityManager em;

    final FakeLlmClient llmClient = new FakeLlmClient();
    final FileCompletion fileCompletion = mock(FileCompletion.class);
    final InMemoryTaskQueue queue = InMemoryTaskQueue.manual();
    final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    QuizGenerationJob job;
    FilterWorker worker;

    private static final GeneratedQuiz GOOD = new GeneratedQuiz("TCP 의 연결 방식은?", "연결형",
            List.of("연결형", "비연결형", "무상태", "브로드캐스트"), 1, false, BatchWorkerFixture.TEXT, List.of(7), true);
    private static final GeneratedQuiz REJECTED = new GeneratedQuiz("TCP 는?", "프로토콜",
            List.of("프로토콜", "언어", "기계", "사람"), 1, false, BatchWorkerFixture.TEXT, List.of(7), true);
    private static final GeneratedQuiz BAD_CHOICES = new GeneratedQuiz("TCP 의 계층은?", "전송",
            List.of("응용", "네트워크"), 1, false, BatchWorkerFixture.TEXT, List.of(7), true);

    @BeforeEach
    void setUp() {
        job = BatchWorkerFixture.seed(jobRepository, folderRepository, contents, chunkings, chunks, batches);
        em.flush();
        em.clear();
        worker = worker(llmClient);
    }

    private FilterWorker worker(FakeLlmClient llm) {
        QueueProperties properties = new QueueProperties(QueueProperties.Transport.MEMORY, 20, Map.of(
                GenerationQueues.FILTER, new QueueProperties.Spec("", 4, Duration.ofSeconds(300), 3)));
        return new FilterWorker(batches, chunks, chunkings, jobRepository, contents, generatingFolders,
                new ReviewCardService(cards), QueueTestSupport.stages(llm).runner(), QueueTestSupport.settings(),
                new ChunkCompletion(chunkings, chunks), fileCompletion, QueueTestSupport.releaser(fairRelease, queue, 0), properties, transactionManager,
                registry, queueJobs, new QueueMetrics(registry));
    }

    private TaskEnvelope envelope(int receiveCount) {
        return new TaskEnvelope(GenerationQueues.FILTER, "m-1", new QueueMessage(job.getId(), "file-1", "b-1").toJson(),
                receiveCount);
    }

    private List<Quiz> folderQuizzes() {
        em.flush();
        em.clear();
        return folderRepository.findById(job.getFolderId()).orElseThrow().getQuizzes();
    }

    @Nested
    class 공개 {

        @Test
        void 유지_문항을_바로_폴더에_붙이고_카드를_만들며_마지막_묶음이면_청크와_파일을_끝낸다() {
            // given
            batches.markGenerated("b-1", QueueJson.write(List.of(GOOD, REJECTED)), 0);
            QueueTestSupport.respond(llmClient, "quiz_filter", """
                    {"verdicts":[{"quiz":1,"keep":true,"reason":"ok","score":90},
                                 {"quiz":2,"keep":false,"reason":"모호","score":20}]}
                    """);

            // when
            worker.handle(envelope(1));

            // then
            List<Quiz> quizzes = folderQuizzes();
            assertThat(quizzes).singleElement().satisfies(quiz -> {
                assertThat(quiz.getQuestion()).isEqualTo("TCP 의 연결 방식은?");
                assertThat(quiz.getTopicId()).isEqualTo("ch-1");
                assertThat(quiz.getConceptId()).isEqualTo("k-1");
                assertThat(quiz.getEvidencePages()).containsExactly(7);
                assertThat(quiz.getSourceFileId()).isEqualTo("file-1");
                assertThat(quiz.getSourceName()).isEqualTo("a.pdf");
                assertThat(quiz.getSourceType()).isEqualTo(SourceType.FILE);
                assertThat(cards.findByQuizId(quiz.getId())).isPresent();
            });
            GenerationBatch batch = batches.findById("b-1").orElseThrow();
            assertThat(batch.status()).isEqualTo(GenerationBatch.Status.DONE);
            assertThat(batch.kept()).isEqualTo(1);
            assertThat(chunks.findById("ch-1").orElseThrow().status()).isEqualTo(GenerationChunk.Status.COMPLETED);
            assertThat(chunkings.find(job.getId(), "file-1").orElseThrow().status())
                    .isEqualTo(GenerationChunking.Status.ALL_CHUNKS_DONE);
            verify(fileCompletion).complete(job.getId(), "file-1");
        }

        @Test
        void 보기가_불량한_문항은_공개하지_않는다() {
            // given — 정답이 보기에 없다
            batches.markGenerated("b-1", QueueJson.write(List.of(BAD_CHOICES)), 0);
            QueueTestSupport.respond(llmClient, "quiz_filter", """
                    {"verdicts":[{"quiz":1,"keep":true,"reason":"ok","score":90}]}
                    """);

            // when
            worker.handle(envelope(1));

            // then
            assertThat(folderQuizzes()).isEmpty();
            assertThat(batches.findById("b-1").orElseThrow().status()).isEqualTo(GenerationBatch.Status.DONE);
        }

        @Test
        void 재전달되면_다시_붙이지_않는다() {
            // given
            batches.markGenerated("b-1", QueueJson.write(List.of(GOOD)), 0);
            QueueTestSupport.respond(llmClient, "quiz_filter", """
                    {"verdicts":[{"quiz":1,"keep":true,"reason":"ok","score":90}]}
                    """, """
                    {"verdicts":[{"quiz":1,"keep":true,"reason":"ok","score":90}]}
                    """);
            worker.handle(envelope(1));

            // when
            worker.handle(envelope(2));

            // then
            assertThat(folderQuizzes()).hasSize(1);
            assertThat(chunkings.find(job.getId(), "file-1").orElseThrow().chunksDone()).isEqualTo(1);
        }
    }

    @Nested
    class 첫_문항 {

        @Test
        void 잡에서_처음_문항을_공개한_묶음이_첫_문항_시간을_잰다() {
            // given
            batches.markGenerated("b-1", QueueJson.write(List.of(GOOD)), 0);
            QueueTestSupport.respond(llmClient, "quiz_filter", """
                    {"verdicts":[{"quiz":1,"keep":true,"reason":"ok","score":90}]}
                    """);

            // when
            worker.handle(envelope(1));

            // then
            assertThat(registry.get("quiz.generation.first_quiz").timer().count()).isEqualTo(1);
            assertThat(queueJobs.markFirstQuiz(job.getId(), java.time.Instant.now())).isFalse();
        }

        @Test
        void 공개한_문항이_없는_묶음은_첫_문항으로_치지_않는다() {
            // given
            batches.markGenerated("b-1", QueueJson.write(List.of(BAD_CHOICES)), 0);
            QueueTestSupport.respond(llmClient, "quiz_filter", """
                    {"verdicts":[{"quiz":1,"keep":true,"reason":"ok","score":90}]}
                    """);

            // when
            worker.handle(envelope(1));

            // then
            assertThat(registry.get("quiz.generation.first_quiz").timer().count()).isZero();
            assertThat(queueJobs.markFirstQuiz(job.getId(), java.time.Instant.now())).isTrue();
        }
    }

    @Nested
    class 실패 {

        @Test
        void 일시_오류는_던지고_아무것도_공개하지_않는다() {
            // given
            batches.markGenerated("b-1", QueueJson.write(List.of(GOOD)), 0);
            llmClient.structuredErrors.put("quiz_filter", new ArrayDeque<>(List.of(new IllegalStateException("타임아웃"))));

            // when & then
            assertThatThrownBy(() -> worker.handle(envelope(1))).isInstanceOf(IllegalStateException.class);
            assertThat(folderQuizzes()).isEmpty();
            assertThat(batches.findById("b-1").orElseThrow().status()).isEqualTo(GenerationBatch.Status.GENERATED);
            verify(fileCompletion, never()).complete(job.getId(), "file-1");
        }

        @Test
        void 잡_행이_없으면_LLM_을_부르지_않고_첫_수신에_묶음을_실패시킨다() {
            // given
            batches.markGenerated("b-1", QueueJson.write(List.of(GOOD)), 0);
            jobRepository.deleteById(job.getId());
            em.flush();
            em.clear();

            // when
            worker.handle(envelope(1));

            // then
            assertThat(llmClient.structuredPrompts).isEmpty();
            assertThat(folderQuizzes()).isEmpty();
            assertThat(batches.findById("b-1").orElseThrow().status()).isEqualTo(GenerationBatch.Status.FAILED);
            verify(fileCompletion).complete(job.getId(), "file-1");
        }

        // DEV-705: 파일이 이미 실패했으면 문항을 공개하면 안 된다 — 잡이 성공하면 그 파일은 removeSources + 환불되는데 문항만 남는다
        @Test
        void 파일이_이미_실패했으면_LLM_을_부르지_않고_첫_수신에_묶음을_실패시킨다() {
            // given
            batches.markGenerated("b-1", QueueJson.write(List.of(GOOD)), 0);
            chunkings.markFailed("c-1", "UNKNOWN", "청킹이 거듭 실패");

            // when
            worker.handle(envelope(1));

            // then
            assertThat(llmClient.structuredPrompts).isEmpty();
            assertThat(folderQuizzes()).isEmpty();
            GenerationBatch batch = batches.findById("b-1").orElseThrow();
            assertThat(batch.status()).isEqualTo(GenerationBatch.Status.FAILED);
            assertThat(batch.errorMessage()).isEqualTo("파일이 이미 끝남: file-1 (FAILED)");
            verify(fileCompletion, never()).complete(job.getId(), "file-1");
        }

        @Test
        void 필터_중에_파일이_실패하면_묶음은_끝내되_문항과_카드를_공개하지_않는다() {
            // given — 필터 LLM 이 도는 사이 파일이 실패로 끝난다(준비 정체 포기·청킹 거듭 실패)
            batches.markGenerated("b-1", QueueJson.write(List.of(GOOD)), 0);
            FakeLlmClient failingFile = new FakeLlmClient() {
                @Override
                public String completeStructured(String modelId, String systemPrompt, String userPrompt,
                                                 String schemaName, String schemaJson, int maxOutputTokens) {
                    chunkings.markFailed("c-1", "UNKNOWN", "파일 준비가 멈췼습니다.");
                    return super.completeStructured(modelId, systemPrompt, userPrompt, schemaName, schemaJson,
                            maxOutputTokens);
                }
            };
            QueueTestSupport.respond(failingFile, "quiz_filter", """
                    {"verdicts":[{"quiz":1,"keep":true,"reason":"ok","score":90}]}
                    """);

            // when
            worker(failingFile).handle(envelope(1));

            // then
            assertThat(failingFile.structuredPrompts).hasSize(1);
            assertThat(folderQuizzes()).isEmpty();
            io.micrometer.core.instrument.Counter published = registry.find("quiz.generation.queue.published").counter();
            assertThat(published == null ? 0 : published.count()).isZero();
            GenerationBatch batch = batches.findById("b-1").orElseThrow();
            assertThat(batch.status()).isEqualTo(GenerationBatch.Status.DONE);
            assertThat(batch.kept()).isEqualTo(1);
            assertThat(chunks.findById("ch-1").orElseThrow().status()).isEqualTo(GenerationChunk.Status.COMPLETED);
            assertThat(chunkings.find(job.getId(), "file-1").orElseThrow().status())
                    .isEqualTo(GenerationChunking.Status.FAILED);
            assertThat(registry.get("quiz.generation.first_quiz").timer().count()).isZero();
            verify(fileCompletion, never()).complete(job.getId(), "file-1");
        }

        @Test
        void 잡이_진행_중이_아니면_LLM_을_부르지_않고_첫_수신에_묶음을_실패시킨다() {
            // given
            batches.markGenerated("b-1", QueueJson.write(List.of(GOOD)), 0);
            String folderId = job.getFolderId();
            job.fail("다른 파일이 먼저 끝나 잡이 실패로 끝남");
            jobRepository.save(job);
            em.flush();
            em.clear();

            // when
            worker.handle(envelope(1));

            // then
            assertThat(llmClient.structuredPrompts).isEmpty();
            assertThat(folderRepository.findById(folderId).orElseThrow().getQuizzes()).isEmpty();
            GenerationBatch batch = batches.findById("b-1").orElseThrow();
            assertThat(batch.status()).isEqualTo(GenerationBatch.Status.FAILED);
            assertThat(batch.errorMessage()).isEqualTo("잡이 진행 중이 아님: " + job.getId() + " (FAILED)");
        }
    }
}
