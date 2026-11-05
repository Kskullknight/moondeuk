package kr.moondeuk.api.review.generation.queue;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedDeque;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;

import kr.moondeuk.api.content.domain.Content;
import kr.moondeuk.api.content.domain.FileType;
import kr.moondeuk.api.content.repository.ContentRepository;
import kr.moondeuk.api.review.generation.domain.QuizGenerationJob;
import kr.moondeuk.api.review.generation.domain.QuizGenerationStatus;
import kr.moondeuk.api.review.generation.domain.staged.ChunkOutcome.GeneratedQuiz;
import kr.moondeuk.api.review.generation.infrastructure.ai.LlmClient;
import kr.moondeuk.api.review.generation.queue.application.ChunkInputWorker;
import kr.moondeuk.api.review.generation.queue.application.FilterWorker;
import kr.moondeuk.api.review.generation.queue.application.GenerationQueues;
import kr.moondeuk.api.review.generation.queue.application.QueueMessage;
import kr.moondeuk.api.review.generation.queue.domain.GenerationBatch;
import kr.moondeuk.api.review.generation.queue.domain.GenerationChunk;
import kr.moondeuk.api.review.generation.queue.domain.GenerationChunking;
import kr.moondeuk.api.review.generation.queue.domain.GenerationWindow;
import kr.moondeuk.api.review.generation.queue.repository.GenerationBatchRepository;
import kr.moondeuk.api.review.generation.queue.repository.GenerationChunkRepository;
import kr.moondeuk.api.review.generation.queue.repository.GenerationChunkingRepository;
import kr.moondeuk.api.review.generation.queue.repository.GenerationWindowRepository;
import kr.moondeuk.api.review.generation.repository.QuizGenerationJobRepository;
import kr.moondeuk.api.review.quiz.domain.QuizFolder;
import kr.moondeuk.api.review.quiz.repository.QuizFolderRepository;
import kr.moondeuk.api.shared.infrastructure.queue.TaskEnvelope;
import kr.moondeuk.api.support.AbstractConcurrencyIntegrationTest;
import kr.moondeuk.api.support.FakeLlmClient;

// 큐 경로 동시성(DEV-694) — 실제 워커·MySQL·커넥션 풀 2. 표준 큐는 같은 파일·청크의 메시지를 동시에 넘길 수 있다:
//   같은 청크의 묶음 둘이 동시에 끝나도 청크 종결·파일 카운터·파일·잡 마무리는 한 번(행 잠금 아래 조건부 UPDATE),
//   같은 파일의 청킹 신호 둘이 동시에 와도 청크는 한 번만 만든다(파일 행 FOR UPDATE + 커서 조건).
class GenerationQueueConcurrencyTest extends AbstractConcurrencyIntegrationTest {

    @Autowired
    QuizGenerationJobRepository jobRepository;

    @Autowired
    QuizFolderRepository folderRepository;

    @Autowired
    ContentRepository contentRepository;

    @Autowired
    GenerationChunkingRepository chunkings;

    @Autowired
    GenerationWindowRepository windows;

    @Autowired
    GenerationChunkRepository chunks;

    @Autowired
    GenerationBatchRepository batches;

    @Autowired
    FilterWorker filterWorker;

    @Autowired
    org.springframework.transaction.PlatformTransactionManager transactionManager;

    @Autowired
    ChunkInputWorker chunkInputWorker;

    @Autowired
    @Qualifier("sdkBedrockLlmClient")
    LlmClient llmClient;

    private static final String TEXT = "TCP 는 연결형 프로토콜이다.";

    @Autowired
    kr.moondeuk.api.shared.infrastructure.queue.TaskQueue taskQueue;

    @BeforeEach
    void setUp() {
        ((FakeLlmClient) llmClient).structuredResponses.clear();
        ((kr.moondeuk.api.shared.infrastructure.queue.InMemoryTaskQueue) taskQueue).clear();
    }

    @org.junit.jupiter.api.AfterEach
    void tearDown() {
        // 워커가 낸 다음 단계 메시지를 남기지 않는다 — 공유 큐를 쓰는 다른 테스트와 섞이지 않게
        ((kr.moondeuk.api.shared.infrastructure.queue.InMemoryTaskQueue) taskQueue).clear();
    }

    private QuizGenerationJob runningJob(String fileId) {
        QuizGenerationJob job = QuizGenerationJob.start("member-conc", "동시성",
                List.of(new QuizGenerationJob.JobFile(fileId, fileId + ".pdf", 1)));
        job.useQueuePipeline();
        job.run();
        QuizFolder folder = QuizFolder.createEmpty("member-conc", "동시성", List.of(), job.getId());
        folderRepository.save(folder);
        job.attachFolder(folder.getId());
        jobRepository.save(job);
        contentRepository.save(Content.create(fileId, "member-conc", fileId + ".pdf", FileType.PDF, 10L, "s3://" + fileId));
        return job;
    }

    @Test
    void 같은_청크의_묶음_둘이_동시에_끝나도_청크와_파일과_잡은_한_번만_끝난다() throws Exception {
        // given
        String fileId = UUID.randomUUID().toString();
        QuizGenerationJob job = runningJob(fileId);
        String chunkingId = UUID.randomUUID().toString();
        chunkings.insert(GenerationChunking.preparing(chunkingId, job.getId(), fileId));
        chunkings.startWindows(chunkingId, 1, GenerationChunking.Status.TRANSCRIBING);
        chunkings.advance(chunkingId, 0, 1, "{}", 1, 1, GenerationChunking.Status.CHUNKED);
        String chunkId = UUID.randomUUID().toString();
        chunks.insertAll(List.of(GenerationChunk.pending(chunkId, job.getId(), fileId, 1, TEXT, "[]")));
        chunks.markConcepted(chunkId, "TCP", null, "FACT", null, 2);
        String concepts = "[{\"conceptId\":\"k\",\"index\":1,\"name\":\"TCP\",\"definition\":\"연결형\"}]";
        List<String> batchIds = List.of(UUID.randomUUID().toString(), UUID.randomUUID().toString());
        for (int i = 0; i < 2; i++) {
            batches.insertAll(List.of(GenerationBatch.pending(batchIds.get(i), chunkId, job.getId(), fileId, i, concepts)));
            GeneratedQuiz quiz = new GeneratedQuiz("TCP 의 연결 방식은? " + i, "연결형",
                    List.of("연결형", "비연결형", "무상태"), 1, false, TEXT, List.of(), true);
            batches.markGenerated(batchIds.get(i), new com.fasterxml.jackson.databind.ObjectMapper()
                    .writeValueAsString(List.of(quiz)), 0);
        }
        String keep = "{\"verdicts\":[{\"quiz\":1,\"keep\":true,\"reason\":\"ok\",\"score\":90}]}";
        ((FakeLlmClient) llmClient).structuredResponses.put("quiz_filter", new ConcurrentLinkedDeque<>(List.of(keep, keep)));

        // when
        List<Throwable> failures = runConcurrently(batchIds, batchId -> filterWorker.handle(new TaskEnvelope(
                GenerationQueues.FILTER, batchId, new QueueMessage(job.getId(), fileId, batchId).toJson(), 1)));

        // then
        assertThat(failures).isEmpty();
        assertThat(chunks.findById(chunkId).orElseThrow())
                .extracting(GenerationChunk::status, GenerationChunk::batchesDone)
                .containsExactly(GenerationChunk.Status.COMPLETED, 2);
        GenerationChunking chunking = chunkings.find(job.getId(), fileId).orElseThrow();
        assertThat(chunking.chunksDone()).isEqualTo(1);
        assertThat(chunking.status()).isEqualTo(GenerationChunking.Status.FINALIZED);
        QuizGenerationJob done = jobRepository.findById(job.getId()).orElseThrow();
        assertThat(done.getStatus()).isEqualTo(QuizGenerationStatus.SUCCEEDED);
        Integer quizzes = new org.springframework.transaction.support.TransactionTemplate(transactionManager).execute(
                status -> folderRepository.findById(job.getFolderId()).orElseThrow().getQuizzes().size());
        assertThat(quizzes).isEqualTo(2);
    }

    @Test
    void 같은_파일의_청킹_신호_둘이_동시에_와도_청크는_한_번만_만든다() throws Exception {
        // given — 두 창 모두 전사가 끝났다
        String fileId = UUID.randomUUID().toString();
        QuizGenerationJob job = runningJob(fileId);
        String chunkingId = UUID.randomUUID().toString();
        chunkings.insert(GenerationChunking.preparing(chunkingId, job.getId(), fileId));
        chunkings.startWindows(chunkingId, 2, GenerationChunking.Status.TRANSCRIBING);
        for (int i = 0; i < 2; i++) {
            String windowId = UUID.randomUUID().toString();
            windows.insertAll(List.of(GenerationWindow.pending(windowId, job.getId(), fileId, i, i + 1, i + 1, "k" + i)));
            windows.markDone(windowId, "<<<PAGE " + (i + 1) + ">>>\n창 " + i + " 의 문장이다. 두 번째 문장이다.", 10L);
        }

        // when
        List<Throwable> failures = runConcurrently(2, () -> chunkInputWorker.handle(new TaskEnvelope(
                GenerationQueues.CHUNK_INPUT, "m", QueueMessage.ofFile(job.getId(), fileId).toJson(), 1)));

        // then
        assertThat(failures).isEmpty();
        GenerationChunking chunking = chunkings.find(job.getId(), fileId).orElseThrow();
        assertThat(chunking.status()).isEqualTo(GenerationChunking.Status.CHUNKED);
        assertThat(chunking.nextWindow()).isEqualTo(2);
        List<GenerationChunk> saved = chunks.findAllByFile(job.getId(), fileId);
        assertThat(saved).hasSize(chunking.chunksTotal()).extracting(GenerationChunk::seq).doesNotHaveDuplicates();
    }
}
