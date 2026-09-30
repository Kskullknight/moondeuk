package kr.moondeuk.api.review.generation.repository;

import kr.moondeuk.api.review.generation.domain.GenerationSource;
import kr.moondeuk.api.review.generation.domain.QuizGenerationJob;
import kr.moondeuk.api.review.generation.domain.QuizGenerationStatus;
import kr.moondeuk.api.support.AbstractPersistenceTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import static org.assertj.core.api.Assertions.assertThat;

class QuizGenerationJobPersistenceTest extends AbstractPersistenceTest {

    @Autowired
    QuizGenerationJobRepository jobRepository;

    @Test
    void 잡을_저장하고_조회한다() {
        // given
        QuizGenerationJob job = QuizGenerationJob.start("member-1", "노션 노트",
                java.util.List.of(new QuizGenerationJob.JobFile("notion-page-1", "노션 노트")));

        // when
        jobRepository.save(job);

        // then
        assertThat(jobRepository.findById(job.getId())).isPresent();
    }

    @Test
    void 이미지_출처를_저장하고_복원한다() {
        // 기본(미지정)은 FILE, 명시하면 IMAGE 로 왕복된다(DEV-571).
        QuizGenerationJob fileJob = QuizGenerationJob.start("member-1", "파일 노트",
                java.util.List.of(new QuizGenerationJob.JobFile("file-1", "파일 노트")));
        QuizGenerationJob imageJob = QuizGenerationJob.start("member-1", "필기 사진",
                java.util.List.of(new QuizGenerationJob.JobFile("file-2", "필기 사진")),
                GenerationSource.IMAGE);
        jobRepository.save(fileJob);
        jobRepository.save(imageJob);

        assertThat(jobRepository.findById(fileJob.getId()).orElseThrow().getSource())
                .isEqualTo(GenerationSource.FILE);
        assertThat(jobRepository.findById(imageJob.getId()).orElseThrow().getSource())
                .isEqualTo(GenerationSource.IMAGE);
    }

    @Test
    void 잡_상태_변경을_저장하면_조회에_반영된다() {
        // given
        QuizGenerationJob job = QuizGenerationJob.start("member-1", "노션 노트",
                java.util.List.of(new QuizGenerationJob.JobFile("notion-page-1", "노션 노트")));
        jobRepository.save(job);

        // when
        job.run();
        job.succeed("folder-1");
        jobRepository.save(job);

        // then
        QuizGenerationJob found = jobRepository.findById(job.getId()).orElseThrow();
        assertThat(found.getStatus()).isEqualTo(QuizGenerationStatus.SUCCEEDED);
        assertThat(found.getProgress()).isEqualTo(100);
        assertThat(found.getFolderId()).isEqualTo("folder-1");
    }

    @Test
    void 끝나지_않은_잡을_전부_FAILED로_정리한다() {
        // given
        QuizGenerationJob pending = jobRepository.save(
                QuizGenerationJob.start("member-1", "페이지1",
                        java.util.List.of(new QuizGenerationJob.JobFile("page-1", "페이지1"))));
        QuizGenerationJob running = QuizGenerationJob.start("member-1", "페이지2",
                java.util.List.of(new QuizGenerationJob.JobFile("page-2", "페이지2")));
        running.run();
        jobRepository.save(running);
        QuizGenerationJob succeeded = QuizGenerationJob.start("member-1", "페이지3",
                java.util.List.of(new QuizGenerationJob.JobFile("page-3", "페이지3")));
        succeeded.run();
        succeeded.fileSucceeded("page-3");
        succeeded.succeed("folder-1");
        jobRepository.save(succeeded);

        // when
        jobRepository.markAllUnfinishedAsFailed();

        // then
        assertThat(jobRepository.findById(pending.getId()).orElseThrow().getStatus())
                .isEqualTo(QuizGenerationStatus.FAILED);
        assertThat(jobRepository.findById(running.getId()).orElseThrow().getStatus())
                .isEqualTo(QuizGenerationStatus.FAILED);
        assertThat(jobRepository.findById(succeeded.getId()).orElseThrow().getStatus())
                .isEqualTo(QuizGenerationStatus.SUCCEEDED);
    }
}
