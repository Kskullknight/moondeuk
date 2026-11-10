package kr.moondeuk.api.review.generation.queue.application;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jpa.test.autoconfigure.TestEntityManager;
import org.springframework.transaction.PlatformTransactionManager;

import kr.moondeuk.api.review.generation.domain.QuizGenerationFailureCode;
import kr.moondeuk.api.review.generation.domain.QuizGenerationFileStatus;
import kr.moondeuk.api.review.generation.domain.QuizGenerationJob;
import kr.moondeuk.api.content.domain.Content;
import kr.moondeuk.api.content.domain.FileType;
import kr.moondeuk.api.content.repository.ContentRepository;
import kr.moondeuk.api.review.generation.domain.staged.VocabEntry;
import kr.moondeuk.api.review.generation.queue.domain.GenerationChunk;
import kr.moondeuk.api.review.generation.queue.domain.GenerationChunking;
import kr.moondeuk.api.review.generation.queue.repository.GenerationChunkRepository;
import kr.moondeuk.api.review.generation.queue.repository.GenerationChunkingRepository;
import kr.moondeuk.api.review.generation.queue.repository.QueueJobRepository;
import kr.moondeuk.api.review.generation.repository.QuizGenerationJobRepository;
import kr.moondeuk.api.review.quiz.domain.Quiz;
import kr.moondeuk.api.review.quiz.domain.QuizCommand;
import kr.moondeuk.api.review.quiz.domain.QuizFolder;
import kr.moondeuk.api.review.quiz.domain.SourceType;
import kr.moondeuk.api.review.quiz.repository.GeneratingFolderRepository;
import kr.moondeuk.api.review.quiz.repository.QuizFolderRepository;
import kr.moondeuk.api.review.reviewcard.application.ReviewCardService;
import kr.moondeuk.api.review.reviewcard.repository.ReviewCardRepository;
import kr.moondeuk.api.review.topic.domain.ConceptRepository;
import kr.moondeuk.api.review.topic.domain.KnowledgeType;
import kr.moondeuk.api.review.topic.domain.Topic;
import kr.moondeuk.api.review.topic.domain.TopicRepository;
import kr.moondeuk.api.support.AbstractPersistenceTest;

// 파일 실패(DEV-694) — 준비·청킹이 영구 오류로 끝나면 파일 청킹 행과 잡 파일 행을 한 번만 실패로 바꾸고 잡 마무리를 부른다.
class FileCompletionTest extends AbstractPersistenceTest {

    @Autowired
    GenerationChunkingRepository chunkings;

    @Autowired
    QueueJobRepository queueJobs;

    @Autowired
    QuizGenerationJobRepository jobRepository;

    @Autowired
    PlatformTransactionManager transactionManager;

    @Autowired
    TestEntityManager em;

    @Autowired
    GenerationChunkRepository chunks;

    @Autowired
    QuizFolderRepository folders;

    @Autowired
    GeneratingFolderRepository generatingFolders;

    @Autowired
    ContentRepository contents;

    @Autowired
    TopicRepository topics;

    @Autowired
    ConceptRepository concepts;

    @Autowired
    ReviewCardRepository cards;

    final JobCompletion jobCompletion = mock(JobCompletion.class);
    final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    FileCompletion completion;

    @BeforeEach
    void setUp() {
        completion = new FileCompletion(chunkings, chunks, queueJobs, jobRepository, contents, generatingFolders, concepts,
                new ReviewCardService(cards), jobCompletion, transactionManager, new QueueMetrics(registry));
    }

    private QuizGenerationJob runningJob() {
        QuizGenerationJob job = QuizGenerationJob.start("member-1", "1주차",
                List.of(new QuizGenerationJob.JobFile("file-1", "a.pdf", 3)));
        job.useQueuePipeline();
        job.run();
        QuizFolder folder = QuizFolder.createEmpty("member-1", "1주차", List.of(), job.getId());
        folders.save(folder);
        job.attachFolder(folder.getId());
        jobRepository.save(job);
        contents.save(Content.create("file-1", "member-1", "a.pdf", FileType.PDF, 10L, "s3://a"));
        chunkings.insert(GenerationChunking.preparing("c-1", job.getId(), "file-1"));
        em.flush();
        em.clear();
        return job;
    }

    // 모든 청크가 끝난 파일을 마무리한다 — 단어장 청크는 파일 전체에서 단어를 골라 문항을 만들고, 공개 문항 수로 성공·실패를 정한다
    @Nested
    class 마무리 {

        private void allChunksDone(QuizGenerationJob job, int chunkCount) {
            chunkings.startWindows("c-1", 1, GenerationChunking.Status.TRANSCRIBING);
            chunkings.advance("c-1", 0, 1, "{}", chunkCount, 10, GenerationChunking.Status.CHUNKED);
            for (int i = 0; i < chunkCount; i++) {
                chunkings.chunkFinished("c-1");
            }
            chunkings.markAllChunksDone("c-1");
        }

        private void publish(QuizGenerationJob job, String question) {
            QuizCommand command = new QuizCommand(question, "정답", List.of("정답", "오답"))
                    .withSource("file-1", "a.pdf", SourceType.FILE);
            generatingFolders.appendQuizzes(job.getFolderId(),
                    List.of(QuizFolder.draftToQuiz(command, job.getFolderId(), java.time.Instant.now())));
        }

        @Test
        void 공개된_문항이_있으면_파일을_성공으로_끝내고_잡_마무리를_부른다() {
            // given
            QuizGenerationJob job = runningJob();
            chunks.insertAll(List.of(GenerationChunk.pending("ch-1", job.getId(), "file-1", 1, "본문", "[]")));
            chunks.markConcepted("ch-1", "주제", null, "FACT", null, 1);
            allChunksDone(job, 1);
            publish(job, "세포란?");

            // when
            completion.complete(job.getId(), "file-1");

            // then
            assertThat(chunkings.find(job.getId(), "file-1").orElseThrow().status())
                    .isEqualTo(GenerationChunking.Status.FINALIZED);
            em.clear();
            assertThat(jobRepository.findById(job.getId()).orElseThrow().getFiles().get(0).getStatus())
                    .isEqualTo(QuizGenerationFileStatus.SUCCEEDED);
            verify(jobCompletion).complete(job.getId());
        }

        @Test
        void 모든_청크가_건너뛰어졌으면_개념_추출_실패로_끝낸다() {
            // given
            QuizGenerationJob job = runningJob();
            chunks.insertAll(List.of(GenerationChunk.pending("ch-1", job.getId(), "file-1", 1, "목차", "[]")));
            chunks.markSkipped("ch-1", "목차", null, "FACT", null);
            allChunksDone(job, 1);

            // when
            completion.complete(job.getId(), "file-1");

            // then
            GenerationChunking chunking = chunkings.find(job.getId(), "file-1").orElseThrow();
            assertThat(chunking.status()).isEqualTo(GenerationChunking.Status.FAILED);
            assertThat(chunking.failureCode()).isEqualTo("CONCEPT_EXTRACTION_EMPTY");
        }

        @Test
        void 공개된_문항이_하나도_없으면_생성_실패로_끝낸다() {
            // given
            QuizGenerationJob job = runningJob();
            chunks.insertAll(List.of(GenerationChunk.pending("ch-1", job.getId(), "file-1", 1, "본문", "[]")));
            chunks.markConcepted("ch-1", "주제", null, "FACT", null, 1);
            allChunksDone(job, 1);

            // when
            completion.complete(job.getId(), "file-1");

            // then
            assertThat(chunkings.find(job.getId(), "file-1").orElseThrow().failureCode()).isEqualTo("AI_ERROR");
            assertThat(registry.get("quiz.generation.queue.unit_failed").tag("stage", "file").counter().count()).isEqualTo(1);
        }

        @Test
        void 단어장_청크는_파일_마무리에서_단어_문항과_개념을_만들어_공개한다() {
            // given — 단어장 청크는 개념 워커가 주제 행만 두고 단어 항목을 남겼다
            QuizGenerationJob job = runningJob();
            List<VocabEntry> entries = List.of("apple", "banana", "cherry", "grape", "lemon").stream()
                    .map(term -> new VocabEntry(term, term + "의 뜻", term + " - 뜻", List.of(1), true)).toList();
            chunks.insertAll(List.of(GenerationChunk.pending("ch-v", job.getId(), "file-1", 1, "단어", "[]")));
            chunks.markVocab("ch-v", "apple ~ lemon", null, QueueJson.write(entries), "단어 목록");
            topics.saveAll(List.of(Topic.createWithId("ch-v", job.getFolderId(), "file-1", 1, "apple ~ lemon", "단어",
                    KnowledgeType.VOCAB, java.time.Instant.now())));
            allChunksDone(job, 1);

            // when
            completion.complete(job.getId(), "file-1");
            completion.complete(job.getId(), "file-1");

            // then
            em.flush();
            em.clear();
            List<Quiz> quizzes = folders.findById(job.getFolderId()).orElseThrow().getQuizzes();
            assertThat(quizzes).hasSize(5).allSatisfy(quiz -> {
                assertThat(quiz.getTopicId()).isEqualTo("ch-v");
                assertThat(quiz.getConceptId()).isNotNull();
                assertThat(quiz.getSourceFileId()).isEqualTo("file-1");
            });
            assertThat(concepts.findAllByTopicIdIn(List.of("ch-v"))).hasSize(5);
            assertThat(chunkings.find(job.getId(), "file-1").orElseThrow().status())
                    .isEqualTo(GenerationChunking.Status.FINALIZED);
        }
    }

    @Nested
    class 실패 {

        @Test
        void 파일_청킹과_잡_파일을_실패로_바꾸고_잡_마무리를_부른다() {
            // given
            QuizGenerationJob job = runningJob();

            // when
            completion.fail(job.getId(), "file-1", QuizGenerationFailureCode.PDF_PROCESSING_FAILED, "창이 너무 큼");

            // then
            assertThat(chunkings.find(job.getId(), "file-1").orElseThrow().status())
                    .isEqualTo(GenerationChunking.Status.FAILED);
            em.clear();
            QuizGenerationJob.JobFile file = jobRepository.findById(job.getId()).orElseThrow().getFiles().get(0);
            assertThat(file.getStatus()).isEqualTo(QuizGenerationFileStatus.FAILED);
            assertThat(file.getFailureCode()).isEqualTo(QuizGenerationFailureCode.PDF_PROCESSING_FAILED);
            assertThat(file.getErrorMessage()).isEqualTo("창이 너무 큼");
            verify(jobCompletion).complete(job.getId());
        }

        @Test
        void 이미_끝난_파일은_바꾸지_않지만_잡_마무리는_다시_확인한다() {
            // given
            QuizGenerationJob job = runningJob();
            completion.fail(job.getId(), "file-1", QuizGenerationFailureCode.PDF_PROCESSING_FAILED, "처음 사유");

            // when
            completion.fail(job.getId(), "file-1", QuizGenerationFailureCode.UNKNOWN, "나중 사유");

            // then
            assertThat(registry.get("quiz.generation.queue.unit_failed").tag("stage", "file").counter().count()).isEqualTo(1);
            em.clear();
            assertThat(jobRepository.findById(job.getId()).orElseThrow().getFiles().get(0).getErrorMessage())
                    .isEqualTo("처음 사유");
            verify(jobCompletion, times(2)).complete(job.getId());
        }
    }
}
