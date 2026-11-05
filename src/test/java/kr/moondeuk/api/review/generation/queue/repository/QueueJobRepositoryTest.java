package kr.moondeuk.api.review.generation.queue.repository;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jpa.test.autoconfigure.TestEntityManager;

import kr.moondeuk.api.review.generation.domain.QuizGenerationFailureCode;
import kr.moondeuk.api.review.generation.domain.QuizGenerationFileStatus;
import kr.moondeuk.api.review.generation.domain.QuizGenerationJob;
import kr.moondeuk.api.review.generation.domain.QuizGenerationStatus;
import kr.moondeuk.api.review.generation.repository.QuizGenerationJobRepository;
import kr.moondeuk.api.support.AbstractPersistenceTest;

// 큐 경로의 잡 상태 쓰기(DEV-694) — 파일이 여러 워커에서 동시에 끝나므로 잡 애그리거트 저장(파일 행 전부 지우고 다시 넣기) 대신
// 파일 행 하나·잡 행 하나를 조건부 UPDATE 로 바꾼다. 잡 종결(RUNNING → SUCCEEDED/FAILED)은 한 번만 이긴다 — 이긴 쪽만 정산·푸시한다.
class QueueJobRepositoryTest extends AbstractPersistenceTest {

    @Autowired
    QueueJobRepository repository;

    @Autowired
    QuizGenerationJobRepository jobRepository;

    @Autowired
    TestEntityManager em;

    private QuizGenerationJob runningJob() {
        QuizGenerationJob job = QuizGenerationJob.start("member-1", "1주차", List.of(
                new QuizGenerationJob.JobFile("file-1", "a.pdf", 3), new QuizGenerationJob.JobFile("file-2", "b.pdf", 2)));
        job.useQueuePipeline();
        job.run();
        job.attachFolder("folder-1");
        jobRepository.save(job);
        em.flush();
        em.clear();
        return job;
    }

    private QuizGenerationJob reload(String jobId) {
        em.clear();
        return jobRepository.findById(jobId).orElseThrow();
    }

    @Nested
    class 파일_종결 {

        @Test
        void 파일은_PENDING_에서_한_번만_성공_또는_실패로_끝나고_남은_파일_수가_준다() {
            // given
            QuizGenerationJob job = runningJob();

            // when
            boolean succeeded = repository.markFileSucceeded(job.getId(), "file-1");
            boolean again = repository.markFileFailed(job.getId(), "file-1", QuizGenerationFailureCode.AI_ERROR, "늦은 실패");
            int pendingAfterOne = repository.countPendingFiles(job.getId());
            boolean failed = repository.markFileFailed(job.getId(), "file-2", QuizGenerationFailureCode.TRANSCRIPTION_EMPTY,
                    "x".repeat(2000));

            // then
            assertThat(succeeded).isTrue();
            assertThat(again).isFalse();
            assertThat(failed).isTrue();
            assertThat(pendingAfterOne).isEqualTo(1);
            assertThat(repository.countPendingFiles(job.getId())).isZero();
            QuizGenerationJob found = reload(job.getId());
            assertThat(found.getFiles()).extracting(QuizGenerationJob.JobFile::getStatus)
                    .containsExactly(QuizGenerationFileStatus.SUCCEEDED, QuizGenerationFileStatus.FAILED);
            assertThat(found.getFiles().get(1).getFailureCode()).isEqualTo(QuizGenerationFailureCode.TRANSCRIPTION_EMPTY);
            assertThat(found.getFiles().get(1).getErrorMessage()).hasSize(1000);
            assertThat(found.getFiles().get(0).getCredits()).isEqualTo(3);
        }
    }

    @Nested
    class 첫_문항 {

        @Test
        void 첫_문항_공개_시각은_잡마다_한_번만_기록된다() {
            // given
            QuizGenerationJob job = runningJob();
            Instant first = Instant.parse("2026-11-03T01:00:00Z");

            // when
            boolean won = repository.markFirstQuiz(job.getId(), first);
            boolean again = repository.markFirstQuiz(job.getId(), first.plusSeconds(10));

            // then
            assertThat(won).isTrue();
            assertThat(again).isFalse();
            Number recorded = (Number) em.getEntityManager().createNativeQuery(
                            "SELECT COUNT(*) FROM quiz_generation_job WHERE job_id = :jobId AND first_quiz_at IS NOT NULL")
                    .setParameter("jobId", job.getId()).getSingleResult();
            assertThat(recorded.intValue()).isEqualTo(1);
        }
    }

    @Nested
    class 잡_종결 {

        @Test
        void 성공은_RUNNING_에서_한_번만_진행률_100_과_최종_폴더명으로_끝난다() {
            // given
            QuizGenerationJob job = runningJob();

            // when
            boolean won = repository.succeed(job.getId(), "AI 제목");
            boolean again = repository.succeed(job.getId(), "다른 제목");

            // then
            assertThat(won).isTrue();
            assertThat(again).isFalse();
            QuizGenerationJob found = reload(job.getId());
            assertThat(found.getStatus()).isEqualTo(QuizGenerationStatus.SUCCEEDED);
            assertThat(found.getProgress()).isEqualTo(100);
            assertThat(found.getFolderName()).isEqualTo("AI 제목");
            assertThat(found.getFolderId()).isEqualTo("folder-1");
        }

        @Test
        void 실패는_RUNNING_에서_한_번만_사유를_남기고_폴더_ID_를_지운다() {
            // given
            QuizGenerationJob job = runningJob();

            // when
            boolean won = repository.fail(job.getId(), QuizGenerationFailureCode.CONCEPT_EXTRACTION_EMPTY, "개념 없음");
            boolean afterFail = repository.succeed(job.getId(), "제목");

            // then
            assertThat(won).isTrue();
            assertThat(afterFail).isFalse();
            QuizGenerationJob found = reload(job.getId());
            assertThat(found.getStatus()).isEqualTo(QuizGenerationStatus.FAILED);
            assertThat(found.getFailureCode()).isEqualTo(QuizGenerationFailureCode.CONCEPT_EXTRACTION_EMPTY);
            assertThat(found.getErrorMessage()).isEqualTo("개념 없음");
            assertThat(found.getFolderId()).isNull();
        }
    }
}
