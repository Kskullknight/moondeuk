package kr.moondeuk.api.review.generation.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import kr.moondeuk.api.review.generation.domain.QuizGenerationFileStatus;
import kr.moondeuk.api.review.generation.domain.QuizGenerationJob;
import kr.moondeuk.api.review.generation.domain.QuizGenerationStatus;
import kr.moondeuk.api.support.AbstractPersistenceTest;

// 진행률 전용 UPDATE(DEV-655) — 높을 때만 progress 를 올리고 잡의 다른 컬럼·파일 행은 건드리지 않는다
class QuizGenerationJobProgressPersistenceTest extends AbstractPersistenceTest {

    @Autowired
    QuizGenerationJobRepository jobRepository;

    @Autowired
    QuizGenerationJobProgressRepository progressRepository;

    private QuizGenerationJob savedRunningJob() {
        QuizGenerationJob job = QuizGenerationJob.start("member-1", "노트",
                List.of(new QuizGenerationJob.JobFile("file-1", "a.pdf"),
                        new QuizGenerationJob.JobFile("file-2", "b.md")));
        job.run();
        job.fileSucceeded("file-1");
        return jobRepository.save(job);
    }

    @Test
    void 저장된_값보다_높으면_진행률을_올린다() {
        // given
        QuizGenerationJob job = savedRunningJob();

        // when
        progressRepository.raiseProgress(job.getId(), 60);

        // then
        assertThat(jobRepository.findById(job.getId()).orElseThrow().getProgress()).isEqualTo(60);
    }

    @Test
    void 저장된_값보다_낮거나_같으면_진행률을_바꾸지_않는다() {
        // given
        QuizGenerationJob job = savedRunningJob();
        progressRepository.raiseProgress(job.getId(), 60);

        // when
        progressRepository.raiseProgress(job.getId(), 55);
        progressRepository.raiseProgress(job.getId(), 60);

        // then
        assertThat(jobRepository.findById(job.getId()).orElseThrow().getProgress()).isEqualTo(60);
    }

    @Test
    void 잡_상태와_파일_행은_바꾸지_않는다() {
        // given
        QuizGenerationJob job = savedRunningJob();

        // when
        progressRepository.raiseProgress(job.getId(), 70);

        // then
        QuizGenerationJob found = jobRepository.findById(job.getId()).orElseThrow();
        assertThat(found.getStatus()).isEqualTo(QuizGenerationStatus.RUNNING);
        assertThat(found.getFiles())
                .extracting(QuizGenerationJob.JobFile::getFileId, QuizGenerationJob.JobFile::getStatus)
                .containsExactly(tuple("file-1", QuizGenerationFileStatus.SUCCEEDED),
                        tuple("file-2", QuizGenerationFileStatus.PENDING));
    }
}
