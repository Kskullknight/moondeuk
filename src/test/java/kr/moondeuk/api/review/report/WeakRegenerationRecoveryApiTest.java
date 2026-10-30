package kr.moondeuk.api.review.report;

import kr.moondeuk.api.connection.application.SyncRecoveryRunner;
import kr.moondeuk.api.review.quiz.domain.Quiz;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * DEV-634 재기동 복구 — 서버가 재생성 잡 도중 죽으면 {@link SyncRecoveryRunner#recover()} 가 미완료 잡을 FAILED 로 정리하면서
 * 폴더 선점({@code quiz_folder.regeneration_job_id})도 NULL 로 되돌린다. 교체는 한 트랜잭션이라 중단된 잡은 폴더·
 * {@code regenerated_at}·{@code report_free_trial} 어느 것도 바꾸지 않았어야 한다. 기존 GENERATE 잡 정리는 그대로다.
 *
 * <p>잡은 테스트 컨텍스트에서 동기 실행돼 "도중에 죽은" 상태를 만들 수 없으므로 RUNNING 행과 선점을 JDBC 로 재현한다.
 */
class WeakRegenerationRecoveryApiTest extends WeakRegenerationApiTestSupport {

    @Autowired
    SyncRecoveryRunner recoveryRunner;

    @Test
    void 재기동_복구는_진행_중_REGENERATE_잡을_FAILED로_정리하고_폴더_선점을_풀되_폴더는_건드리지_않는다() throws Exception {
        Seed seed = seedFreeRegenerableCycle("sub-regen-recovery");
        String memberId = subjectOf(seed.token());
        freeTrial(seed.token(), seed.reportId()).andExpect(status().isOk());
        String regenJobId = insertRunningRegenerationJob(memberId, seed.folderId(), seed.reportId());
        String generateJobId = insertRunningGenerateJob(memberId);
        regenerate(seed.token(), seed.reportId())
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("REGENERATION_IN_PROGRESS"));

        recoveryRunner.recover();

        // 잡 두 종류 모두 FAILED — GENERATE 정리는 회귀 없음
        assertThat(jobStatus(regenJobId)).isEqualTo("FAILED");
        assertThat(jobStatus(generateJobId)).isEqualTo("FAILED");
        // 선점 해제, 폴더·체험 기록 무손상
        assertThat(regenerationJobId(seed.folderId())).isNull();
        assertThat(regeneratedAt(seed.folderId())).isNull();
        assertThat(freeTrialRegeneratedAt(memberId)).isNull();
        for (Quiz quiz : seed.quizzes()) {
            assertThat(isDeleted(quiz.getId())).isFalse();
        }
        assertThat(countActiveQuizzes(seed.folderId())).isEqualTo(4);
        // 다시 재생성할 수 있다
        detail(seed.token(), seed.reportId())
                .andExpect(jsonPath("$.regenerate").value("FREE_TRIAL"))
                .andExpect(jsonPath("$.regenerationJobId").value(nullValue()));
        regenerate(seed.token(), seed.reportId()).andExpect(status().isAccepted());
    }

    @Test
    void 재기동_복구는_이미_끝난_재생성_잡과_그_폴더_상태를_건드리지_않는다() throws Exception {
        Seed seed = seedRegenerableCycle("sub-regen-recovery-finished");
        String jobId = regenerateAccepted(seed.token(), seed);
        Object regeneratedAt = regeneratedAt(seed.folderId());
        Object lock = regenerationJobId(seed.folderId());
        int activeQuizzes = countActiveQuizzes(seed.folderId());

        recoveryRunner.recover();

        assertThat(jobStatus(jobId)).isEqualTo("SUCCEEDED");
        assertThat(regeneratedAt(seed.folderId())).isEqualTo(regeneratedAt);
        assertThat(regenerationJobId(seed.folderId())).isEqualTo(lock);
        assertThat(countActiveQuizzes(seed.folderId())).isEqualTo(activeQuizzes);
        detail(seed.token(), seed.reportId()).andExpect(jsonPath("$.regenerate").value("UNAVAILABLE"));
    }
}
