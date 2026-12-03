package kr.moondeuk.api.review.generation.queue.application;

import kr.moondeuk.api.review.generation.queue.repository.FairReleaseRepository;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import static org.assertj.core.api.Assertions.assertThat;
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
import kr.moondeuk.api.review.quiz.repository.QuizFolderRepository;
import kr.moondeuk.api.shared.infrastructure.queue.InMemoryTaskQueue;
import kr.moondeuk.api.shared.infrastructure.queue.QueueProperties;
import kr.moondeuk.api.shared.infrastructure.queue.TaskEnvelope;
import kr.moondeuk.api.support.AbstractPersistenceTest;
import kr.moondeuk.api.support.FakeLlmClient;

// ④ 생성(DEV-694) — 묶음 개념(묶음 안 번호 1..k)으로 문항을 만들어 GENERATED 로 남기고 필터 메시지를 낸다. 결과를 행에 두므로
// 재전달돼도 다시 생성하지 않는다. 끝내 실패하면 묶음 FAILED 로 청크 카운터를 올린다(모든 묶음 실패면 청크도 실패).
class GenerateWorkerTest extends AbstractPersistenceTest {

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
    ContentRepository contents;

    @Autowired
    PlatformTransactionManager transactionManager;

    @Autowired
    TestEntityManager em;

    final FakeLlmClient llmClient = new FakeLlmClient();
    final FileCompletion fileCompletion = mock(FileCompletion.class);
    final InMemoryTaskQueue queue = InMemoryTaskQueue.manual();
    final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    QuizGenerationJob job;
    GenerateWorker worker;

    @BeforeEach
    void setUp() {
        job = BatchWorkerFixture.seed(jobRepository, folderRepository, contents, chunkings, chunks, batches);
        em.flush();
        em.clear();
        QueueProperties properties = new QueueProperties(QueueProperties.Transport.MEMORY, 20, Map.of(
                GenerationQueues.GENERATE, new QueueProperties.Spec("", 4, Duration.ofSeconds(240), 3)));
        worker = new GenerateWorker(batches, chunks, chunkings, jobRepository, QueueTestSupport.stages(llmClient).runner(),
                QueueTestSupport.settings(), new ChunkCompletion(chunkings, chunks), fileCompletion, QueueTestSupport.releaser(fairRelease, queue, 0), properties,
                transactionManager, new QueueMetrics(registry));
    }

    private TaskEnvelope envelope(int receiveCount) {
        return new TaskEnvelope(GenerationQueues.GENERATE, "m-1", new QueueMessage(job.getId(), "file-1", "b-1").toJson(),
                receiveCount);
    }

    @Nested
    class 생성 {

        @Test
        void 묶음_개념으로_문항을_만들어_GENERATED_로_두고_필터_메시지를_낸다() {
            // given
            QueueTestSupport.respond(llmClient, "quizzes_with_evidence", BatchWorkerFixture.GENERATED);

            // when
            worker.handle(envelope(1));

            // then
            GenerationBatch batch = batches.findById("b-1").orElseThrow();
            assertThat(batch.status()).isEqualTo(GenerationBatch.Status.GENERATED);
            List<GeneratedQuiz> generated = QueueJson.quizzes(batch.generatedJson());
            assertThat(generated).singleElement().satisfies(quiz -> {
                assertThat(quiz.conceptIndex()).isEqualTo(1);
                assertThat(quiz.evidenceMatched()).isTrue();
                assertThat(quiz.pages()).containsExactly(7);
            });
            assertThat(queue.pending(GenerationQueues.FILTER)).extracting(QueueMessage::fromJson)
                    .containsExactly(new QueueMessage(job.getId(), "file-1", "b-1"));
        }

        @Test
        void 이미_생성했으면_다시_만들지_않고_필터_메시지만_다시_낸다() {
            // given
            batches.markGenerated("b-1", "[]", 0);

            // when
            worker.handle(envelope(2));

            // then
            assertThat(llmClient.structuredPrompts).isEmpty();
            assertThat(queue.pending(GenerationQueues.FILTER)).hasSize(1);
        }
    }

    @Nested
    class 실패 {

        @Test
        void 마지막_수신이면_묶음을_실패시키고_모든_묶음이_실패한_청크도_끝내며_파일_마무리를_부른다() {
            // given
            llmClient.structuredErrors.put("quizzes_with_evidence",
                    new ArrayDeque<>(List.of(new IllegalStateException("타임아웃"))));

            // when
            worker.handle(envelope(3));

            // then
            assertThat(batches.findById("b-1").orElseThrow().status()).isEqualTo(GenerationBatch.Status.FAILED);
            assertThat(registry.get("quiz.generation.queue.unit_failed").tag("stage", "batch").counter().count()).isEqualTo(1);
            GenerationChunk chunk = chunks.findById("ch-1").orElseThrow();
            assertThat(chunk.status()).isEqualTo(GenerationChunk.Status.FAILED);
            assertThat(chunk.batchesFailed()).isEqualTo(1);
            assertThat(queue.pending(GenerationQueues.FILTER)).isEmpty();
            verify(fileCompletion).complete(job.getId(), "file-1");
        }

        @Test
        void 잡_행이_없으면_LLM_을_부르지_않고_첫_수신에_묶음을_실패시킨다() {
            // given
            jobRepository.deleteById(job.getId());
            em.flush();
            em.clear();

            // when
            worker.handle(envelope(1));

            // then
            assertThat(llmClient.structuredPrompts).isEmpty();
            assertThat(batches.findById("b-1").orElseThrow().status()).isEqualTo(GenerationBatch.Status.FAILED);
            assertThat(chunks.findById("ch-1").orElseThrow().status()).isEqualTo(GenerationChunk.Status.FAILED);
            assertThat(queue.pending(GenerationQueues.FILTER)).isEmpty();
            verify(fileCompletion).complete(job.getId(), "file-1");
        }

        // DEV-705: 파일이 이미 실패했으면 문항을 만들어도 공개할 수 없다 — LLM 비용만 든다
        @Test
        void 파일이_이미_실패했으면_LLM_을_부르지_않고_첫_수신에_묶음을_실패시킨다() {
            // given
            chunkings.markFailed("c-1", "UNKNOWN", "청킹이 거듭 실패");
            QueueTestSupport.respond(llmClient, "quizzes_with_evidence", BatchWorkerFixture.GENERATED);

            // when
            worker.handle(envelope(1));

            // then
            assertThat(llmClient.structuredPrompts).isEmpty();
            GenerationBatch batch = batches.findById("b-1").orElseThrow();
            assertThat(batch.status()).isEqualTo(GenerationBatch.Status.FAILED);
            assertThat(batch.errorMessage()).isEqualTo("파일이 이미 끝남: file-1 (FAILED)");
            assertThat(chunks.findById("ch-1").orElseThrow().status()).isEqualTo(GenerationChunk.Status.FAILED);
            assertThat(chunkings.find(job.getId(), "file-1").orElseThrow().status())
                    .isEqualTo(GenerationChunking.Status.FAILED);
            assertThat(queue.pending(GenerationQueues.FILTER)).isEmpty();
            verify(fileCompletion, never()).complete(job.getId(), "file-1");
        }

        @Test
        void 잡이_진행_중이_아니면_LLM_을_부르지_않고_첫_수신에_묶음을_실패시킨다() {
            // given
            job.fail("다른 파일이 먼저 끝나 잡이 실패로 끝남");
            jobRepository.save(job);
            em.flush();
            em.clear();

            // when
            worker.handle(envelope(1));

            // then
            assertThat(llmClient.structuredPrompts).isEmpty();
            GenerationBatch batch = batches.findById("b-1").orElseThrow();
            assertThat(batch.status()).isEqualTo(GenerationBatch.Status.FAILED);
            assertThat(batch.errorMessage()).isEqualTo("잡이 진행 중이 아님: " + job.getId() + " (FAILED)");
            assertThat(queue.pending(GenerationQueues.FILTER)).isEmpty();
        }
    }
}
