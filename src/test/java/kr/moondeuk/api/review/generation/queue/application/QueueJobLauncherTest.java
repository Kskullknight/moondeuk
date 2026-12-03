package kr.moondeuk.api.review.generation.queue.application;

import kr.moondeuk.api.review.generation.queue.repository.FairReleaseRepository;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jpa.test.autoconfigure.TestEntityManager;
import org.springframework.transaction.PlatformTransactionManager;

import kr.moondeuk.api.content.domain.Content;
import kr.moondeuk.api.content.domain.FileType;
import kr.moondeuk.api.content.repository.ContentRepository;
import kr.moondeuk.api.review.generation.domain.QuizGenerationJob;
import kr.moondeuk.api.review.generation.domain.QuizGenerationStatus;
import kr.moondeuk.api.review.generation.queue.domain.GenerationChunking;
import kr.moondeuk.api.review.generation.queue.repository.GenerationChunkingRepository;
import kr.moondeuk.api.review.generation.repository.QuizGenerationJobRepository;
import kr.moondeuk.api.review.quiz.domain.QuizFolder;
import kr.moondeuk.api.review.quiz.domain.QuizFolderSource;
import kr.moondeuk.api.review.quiz.domain.SourceType;
import kr.moondeuk.api.review.quiz.repository.QuizFolderRepository;
import kr.moondeuk.api.shared.infrastructure.queue.InMemoryTaskQueue;
import kr.moondeuk.api.shared.infrastructure.queue.TaskQueue;
import kr.moondeuk.api.support.AbstractPersistenceTest;

// 큐 경로 잡 시작(DEV-694) — 과금·잡 저장이 끝난 PENDING 잡을 받아, 문항 없는 생성 중 폴더를 먼저 만들고(앱이 바로 연다)
// 파일마다 청킹 행(PREPARING)을 둔 뒤 파일 준비 메시지를 낸다. 발행은 커밋 뒤 — 유실은 정체 감시가 메운다.
class QueueJobLauncherTest extends AbstractPersistenceTest {

    @Autowired
    FairReleaseRepository fairRelease;

    @Autowired
    QuizGenerationJobRepository jobRepository;

    @Autowired
    ContentRepository contentRepository;

    @Autowired
    QuizFolderRepository folderRepository;

    @Autowired
    GenerationChunkingRepository chunkings;

    @Autowired
    PlatformTransactionManager transactionManager;

    @Autowired
    TestEntityManager em;

    InMemoryTaskQueue queue;

    @BeforeEach
    void setUp() {
        queue = InMemoryTaskQueue.manual();
    }

    private QueueJobLauncher launcher(TaskQueue taskQueue) {
        return launcher(taskQueue, 0);
    }

    // inLine — 퀴즈 생성 작업마다 큐에 세워 둘 메시지 수. 0 이면 파일마다 전부 세운다
    private QueueJobLauncher launcher(TaskQueue taskQueue, int inLine) {
        return new QueueJobLauncher(jobRepository, contentRepository, folderRepository, chunkings,
                QueueTestSupport.releaser(fairRelease, taskQueue, inLine), transactionManager);
    }

    private QuizGenerationJob pendingJob(String... fileIds) {
        List<QuizGenerationJob.JobFile> files = java.util.Arrays.stream(fileIds)
                .map(id -> new QuizGenerationJob.JobFile(id, id + ".pdf", 1)).toList();
        QuizGenerationJob job = QuizGenerationJob.start("member-1", "1주차", files);
        jobRepository.save(job);
        contentRepository.save(Content.create("file-1", "member-1", "a.pdf", FileType.PDF, 10L, "s3://a"));
        contentRepository.save(Content.createFromNotion("page-1", "member-1", "노션", FileType.MD, 10L, "s3://n",
                "notion-page-1"));
        em.flush();
        em.clear();
        return job;
    }

    private QuizGenerationJob reload(String jobId) {
        em.flush();
        em.clear();
        return jobRepository.findById(jobId).orElseThrow();
    }

    @Nested
    class 시작 {

        @Test
        void 파일이_여럿이어도_파일_준비_큐에는_하나만_세운다() {
            // given
            QuizGenerationJob job = pendingJob("file-1", "page-1");

            // when
            launcher(queue, 1).start(job.getId());

            // then — 나머지 파일은 준비 워커가 앞 파일을 꺼낼 때 선다
            assertThat(chunkings.findAllByJob(job.getId())).hasSize(2);
            assertThat(queue.pending(GenerationQueues.PREPARE_FILE)).hasSize(1);
        }

        @Test
        void 생성_중_폴더를_먼저_만들고_잡을_큐_경로로_돌리며_파일마다_준비_메시지를_낸다() {
            // given
            QuizGenerationJob job = pendingJob("file-1", "page-1");

            // when
            launcher(queue).start(job.getId());

            // then
            QuizGenerationJob found = reload(job.getId());
            assertThat(found.getStatus()).isEqualTo(QuizGenerationStatus.RUNNING);
            assertThat(found.getPipeline()).isEqualTo(QuizGenerationJob.Pipeline.QUEUE);
            QuizFolder folder = folderRepository.findById(found.getFolderId()).orElseThrow();
            assertThat(folder.getGeneratingJobId()).isEqualTo(job.getId());
            assertThat(folder.getName()).isEqualTo("1주차");
            assertThat(folder.getQuizzes()).isEmpty();
            assertThat(folder.getSources()).extracting(QuizFolderSource::fileId, QuizFolderSource::sourceType)
                    .containsExactly(tuple("file-1", SourceType.FILE), tuple("page-1", SourceType.NOTION));
            assertThat(chunkings.findAllByJob(job.getId())).extracting(GenerationChunking::fileId, GenerationChunking::status)
                    .containsExactlyInAnyOrder(tuple("file-1", GenerationChunking.Status.PREPARING),
                            tuple("page-1", GenerationChunking.Status.PREPARING));
            assertThat(queue.pending(GenerationQueues.PREPARE_FILE)).extracting(QueueMessage::fromJson)
                    .containsExactly(QueueMessage.ofFile(job.getId(), "file-1"), QueueMessage.ofFile(job.getId(), "page-1"));
        }

        @Test
        void 같은_파일이_두_번_있어도_청킹과_메시지는_하나다() {
            // given
            QuizGenerationJob job = pendingJob("file-1", "file-1");

            // when
            launcher(queue).start(job.getId());

            // then
            assertThat(chunkings.findAllByJob(job.getId())).hasSize(1);
            assertThat(queue.pending(GenerationQueues.PREPARE_FILE)).hasSize(1);
        }

        @Test
        void 이미_시작한_잡은_다시_시작하지_않는다() {
            // given
            QuizGenerationJob job = pendingJob("file-1");
            launcher(queue).start(job.getId());
            String folderId = reload(job.getId()).getFolderId();

            // when
            launcher(queue).start(job.getId());

            // then
            assertThat(reload(job.getId()).getFolderId()).isEqualTo(folderId);
            assertThat(chunkings.findAllByJob(job.getId())).hasSize(1);
            assertThat(queue.published(GenerationQueues.PREPARE_FILE)).isEqualTo(1);
        }
    }

    @Nested
    class 발행_실패 {

        @Test
        void 메시지를_못_내도_시작_상태는_남고_예외를_던지지_않는다() {
            // given — 정체 감시가 PREPARING 으로 남은 파일에 준비 메시지를 다시 낸다
            QuizGenerationJob job = pendingJob("file-1");
            TaskQueue broken = new TaskQueue() {
                @Override
                public void publish(String queueName, String body) {
                    throw new IllegalStateException("SQS 장애");
                }

                @Override
                public void register(String queueName, kr.moondeuk.api.shared.infrastructure.queue.TaskHandler handler) {
                }

                @Override
                public long backlog(String queueName) {
                    return 0;
                }
            };

            // when
            launcher(broken).start(job.getId());

            // then
            assertThat(reload(job.getId()).getStatus()).isEqualTo(QuizGenerationStatus.RUNNING);
            assertThat(chunkings.findAllByJob(job.getId())).extracting(GenerationChunking::status)
                    .containsExactly(GenerationChunking.Status.PREPARING);
        }
    }
}
