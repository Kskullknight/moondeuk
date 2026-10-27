package kr.moondeuk.api.review.generation.repository;

import kr.moondeuk.api.review.generation.domain.FolderNameOrigin;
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
    void 이름_출처를_저장하고_복원한다() {
        // DEV-567 — USER 는 AI 제목으로 덮어쓰지 않는다. 미지정(start 기본)은 AUTO 로 왕복된다.
        QuizGenerationJob autoNamed = QuizGenerationJob.start("member-1", "1주차",
                java.util.List.of(new QuizGenerationJob.JobFile("file-1", "1주차")));
        QuizGenerationJob userNamed = QuizGenerationJob.start("member-1", "내 폴더",
                java.util.List.of(new QuizGenerationJob.JobFile("file-2", "내 폴더")),
                GenerationSource.FILE, FolderNameOrigin.USER);
        jobRepository.save(autoNamed);
        jobRepository.save(userNamed);

        assertThat(jobRepository.findById(autoNamed.getId()).orElseThrow().isAutoNamed()).isTrue();
        assertThat(jobRepository.findById(userNamed.getId()).orElseThrow().isAutoNamed()).isFalse();
    }

    @Test
    void AI_제목으로_갱신한_폴더명이_저장에_반영된다() {
        // DEV-567 — 생성 완료 시 잡 폴더명을 AI 제목으로 바꿔 저장한다. 폴링 응답이 이 값을 읽는다.
        QuizGenerationJob job = QuizGenerationJob.start("member-1", "IMG_1234",
                java.util.List.of(new QuizGenerationJob.JobFile("file-1", "IMG_1234")));
        jobRepository.save(job);

        job.run();
        job.applyGeneratedTitle("운영체제 스케줄링");
        job.succeed("folder-1");
        jobRepository.save(job);

        assertThat(jobRepository.findById(job.getId()).orElseThrow().getFolderName())
                .isEqualTo("운영체제 스케줄링");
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

    @Test
    void REGENERATE_잡은_mode_target_source가_저장되고_되읽힌다() {
        // DEV-634 — 파일 없는 잡. 일반 잡은 GENERATE·null 로 왕복한다.
        QuizGenerationJob regen = QuizGenerationJob.startRegeneration("member-1", "내 폴더", "folder-1", "report-1");
        QuizGenerationJob plain = QuizGenerationJob.start("member-1", "파일 노트",
                java.util.List.of(new QuizGenerationJob.JobFile("file-1", "파일 노트")));
        regen.progressTo(40);
        jobRepository.save(regen);
        jobRepository.save(plain);

        QuizGenerationJob loaded = jobRepository.findById(regen.getId()).orElseThrow();
        assertThat(loaded.getMode()).isEqualTo(kr.moondeuk.api.review.generation.domain.QuizGenerationMode.REGENERATE);
        assertThat(loaded.isRegeneration()).isTrue();
        assertThat(loaded.getTargetFolderId()).isEqualTo("folder-1");
        assertThat(loaded.getSourceReportId()).isEqualTo("report-1");
        assertThat(loaded.getFiles()).isEmpty();
        assertThat(loaded.getProgress()).isEqualTo(40);
        QuizGenerationJob loadedPlain = jobRepository.findById(plain.getId()).orElseThrow();
        assertThat(loadedPlain.isRegeneration()).isFalse();
        assertThat(loadedPlain.getTargetFolderId()).isNull();
    }
}
