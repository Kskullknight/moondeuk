package kr.moondeuk.api.review.quiz.repository;

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import kr.moondeuk.api.review.generation.domain.QuizGenerationJob;
import kr.moondeuk.api.review.generation.repository.QuizGenerationJobRepository;
import kr.moondeuk.api.review.quiz.domain.QuizCommand;
import kr.moondeuk.api.review.quiz.domain.QuizFolder;
import kr.moondeuk.api.review.quiz.domain.SourceType;
import kr.moondeuk.api.support.AbstractPersistenceTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

// DEV-634: 폴더 단위 재생성 선점 락·재생성 시각이 V23 컬럼과 맞는지 고정한다.
class QuizFolderRegenerationPersistenceTest extends AbstractPersistenceTest {

    @Autowired
    QuizFolderRepository folderRepository;

    @Autowired
    QuizGenerationJobRepository jobRepository;

    @PersistenceContext
    EntityManager em;

    // 선점 기준 리포트의 완료 시각 — 이 시각 이후 재생성된 폴더는 선점하지 않는다
    static final Instant REPORT_DONE = Instant.parse("2026-10-20T00:00:00Z");

    @Test
    void 선점은_락이_비어_있으면_성공하고_같은_폴더_두_번째는_실패한다() {
        String folderId = folder();
        QuizGenerationJob j1 = regenJob(folderId);
        QuizGenerationJob j2 = regenJob(folderId);
        j1.run();
        jobRepository.save(j1);
        flushAndClear();

        boolean first = folderRepository.claimRegeneration(folderId, j1.getId(), REPORT_DONE);
        boolean second = folderRepository.claimRegeneration(folderId, j2.getId(), REPORT_DONE);

        assertThat(first).isTrue();
        assertThat(second).isFalse();
        assertThat(folderRepository.regenerationState(folderId).activeJobId()).isEqualTo(j1.getId());
    }

    @Test
    void 잠근_잡이_끝났으면_다음_선점이_덮어쓴다() {
        String folderId = folder();
        QuizGenerationJob j1 = regenJob(folderId);
        QuizGenerationJob j2 = regenJob(folderId);
        assertThat(folderRepository.claimRegeneration(folderId, j1.getId(), REPORT_DONE)).isTrue();
        j1.fail("끝남");
        jobRepository.save(j1);
        flushAndClear();
        assertThat(folderRepository.regenerationState(folderId).activeJobId()).isNull();

        boolean claimed = folderRepository.claimRegeneration(folderId, j2.getId(), REPORT_DONE);

        assertThat(claimed).isTrue();
        assertThat(folderRepository.regenerationState(folderId).activeJobId()).isEqualTo(j2.getId());
    }

    @Test
    void 존재하지_않는_잡_id로_잠긴_폴더도_선점할_수_있다() {
        String folderId = folder();
        assertThat(folderRepository.claimRegeneration(folderId, "ghost-job", REPORT_DONE)).isTrue();
        flushAndClear();
        assertThat(folderRepository.regenerationState(folderId).activeJobId()).isNull();

        assertThat(folderRepository.claimRegeneration(folderId, "next-job", REPORT_DONE)).isTrue();
    }

    @Test
    void 이미_이_리포트_뒤에_재생성된_폴더는_선점_실패() {
        String folderId = folder();
        folderRepository.markRegenerated(folderId, REPORT_DONE.plusSeconds(60));
        flushAndClear();

        assertThat(folderRepository.claimRegeneration(folderId, "late-job", REPORT_DONE)).isFalse();
        // 재생성 시각이 완료와 같은 초여도 "이 리포트 뒤 재생성"(alreadyRegenerated 와 같은 경계)
        folderRepository.markRegenerated(folderId, REPORT_DONE);
        flushAndClear();
        assertThat(folderRepository.claimRegeneration(folderId, "same-second-job", REPORT_DONE)).isFalse();
        assertThat(lockOf(folderId)).isNull();

        // 리포트 완료 전에 재생성됐으면(앞 회독의 재생성) 선점한다
        folderRepository.markRegenerated(folderId, REPORT_DONE.minusSeconds(60));
        flushAndClear();
        assertThat(folderRepository.claimRegeneration(folderId, "next-job", REPORT_DONE)).isTrue();
    }

    @Test
    void release는_같은_jobId일_때만_푼다() {
        String folderId = folder();
        QuizGenerationJob j1 = regenJob(folderId);
        folderRepository.claimRegeneration(folderId, j1.getId(), REPORT_DONE);
        flushAndClear();

        folderRepository.releaseRegeneration(folderId, "other");
        flushAndClear();
        assertThat(lockOf(folderId)).isEqualTo(j1.getId());

        folderRepository.releaseRegeneration(folderId, j1.getId());
        flushAndClear();
        assertThat(lockOf(folderId)).isNull();
    }

    @Test
    void markRegenerated와_regenerationState가_같은_시각을_돌려준다() {
        String folderId = folder();
        assertThat(folderRepository.regenerationState(folderId).regeneratedAt()).isNull();
        Instant now = Instant.parse("2026-10-26T03:04:05Z");

        folderRepository.markRegenerated(folderId, now);
        flushAndClear();

        assertThat(folderRepository.regenerationState(folderId).regeneratedAt().truncatedTo(ChronoUnit.SECONDS))
                .isEqualTo(now);
    }

    @Test
    void 생성_중인_폴더는_재생성을_선점할_수_없다() {
        // given — 큐 경로(DEV-694)는 생성이 끝날 때까지 폴더에 generating_job_id 를 둔다
        QuizFolder generating = QuizFolder.createEmpty("member-1", "생성 중", List.of(), "job-gen");
        folderRepository.save(generating);
        flushAndClear();

        // when
        boolean claimed = folderRepository.claimRegeneration(generating.getId(), "regen-job", REPORT_DONE);

        // then
        assertThat(claimed).isFalse();
    }

    private String folder() {
        QuizFolder folder = QuizFolder.create("member-1", SourceType.FILE, "file-1", "노트",
                List.of(new QuizCommand("q", "a", List.of("a", "b", "c", "d")))).folder();
        folderRepository.save(folder);
        flushAndClear();
        return folder.getId();
    }

    private QuizGenerationJob regenJob(String folderId) {
        QuizGenerationJob job = QuizGenerationJob.startRegeneration("member-1", "노트", folderId, "report-1");
        jobRepository.save(job);
        return job;
    }

    private String lockOf(String folderId) {
        return (String) em.createNativeQuery("SELECT regeneration_job_id FROM quiz_folder WHERE folder_id = :id")
                .setParameter("id", folderId).getSingleResult();
    }

    private void flushAndClear() {
        em.flush();
        em.clear();
    }
}
