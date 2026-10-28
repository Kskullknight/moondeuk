package kr.moondeuk.api.review.report;

import com.jayway.jsonpath.JsonPath;
import kr.moondeuk.api.review.quiz.domain.Quiz;
import kr.moondeuk.api.review.quiz.domain.QuizCommand;
import kr.moondeuk.api.review.quiz.domain.QuizFolder;
import kr.moondeuk.api.review.quiz.domain.QuizFolderSource;
import kr.moondeuk.api.review.quiz.domain.SourceType;
import kr.moondeuk.api.review.report.domain.FolderReport;
import kr.moondeuk.api.review.reviewlog.domain.Grade;
import kr.moondeuk.api.review.topic.domain.Concept;
import kr.moondeuk.api.review.topic.domain.KnowledgeType;
import kr.moondeuk.api.review.topic.domain.Topic;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * DEV-634 약점 기반 후속 퀴즈 재생성 — API 계약(§D)·판정 규칙(§B·§C)·불변식(§F 2~8) 통합 테스트.
 *
 * <p>잡은 요청 스레드에서 동기 실행되므로(ApiTestConfig) POST 202 직후 잡 상태·폴더 교체 결과를 바로 확인한다.
 * 기본 시드: 퀴즈 4개(A1·A2·B1·B2), q2 만 AGAIN → 약점 A2, N=4. 잡 성공 시 옛 개념 퀴즈 4개가 soft-delete 되고 새 세트가 붙는다.
 */
class WeakRegenerationApiTest extends WeakRegenerationApiTestSupport {

    // ===== §D API 계약 =====

    @Test
    void 프리미엄_최신_리포트에서_재생성하면_202와_jobId_folderId를_주고_잡은_REGENERATE_모드로_남는다() throws Exception {
        Seed seed = seedRegenerableCycle("sub-regen-accept");

        detail(seed.token(), seed.reportId())
                .andExpect(jsonPath("$.regenerate").value("PREMIUM"))
                .andExpect(jsonPath("$.regenerationJobId").value(nullValue()));
        String jobId = regenerateAccepted(seed.token(), seed);

        job(seed.token(), jobId)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SUCCEEDED"))
                .andExpect(jsonPath("$.progress").value(100))
                .andExpect(jsonPath("$.folderId").value(seed.folderId()))
                .andExpect(jsonPath("$.failureCode").value(nullValue()));
        List<Map<String, Object>> jobs = regenerationJobs(seed.folderId());
        assertThat(jobs).hasSize(1);
        assertThat(jobs.get(0).get("job_id")).isEqualTo(jobId);
        assertThat(jobs.get(0).get("status")).isEqualTo("SUCCEEDED");
        assertThat(jobs.get(0).get("source_report_id")).isEqualTo(seed.reportId());
    }

    @Test
    void 남의_리포트는_재생성할_수_없다() throws Exception {
        Seed owner = seedRegenerableCycle("sub-regen-owner");
        String intruder = login("sub-regen-intruder");

        regenerate(intruder, owner.reportId()).andExpect(status().isForbidden());

        assertThat(regenerationJobs(owner.folderId())).isEmpty();
        assertThat(isDeleted(owner.quizzes().get(0).getId())).isFalse();
    }

    // §F-8: 2회독 리포트가 생기면 1회독 리포트는 UNAVAILABLE·409 REPORT_NOT_LATEST — 1회독에서 재생성한 적이 없어도.
    @Test
    void 최신_완료_리포트가_아니면_UNAVAILABLE이고_POST는_409_REPORT_NOT_LATEST다() throws Exception {
        Seed seed = seedRegenerableCycle("sub-regen-not-latest");
        String secondReportId = seedSecondCycle(seed);

        detail(seed.token(), seed.reportId())
                .andExpect(jsonPath("$.regenerate").value("UNAVAILABLE"));
        regenerate(seed.token(), seed.reportId())
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("REPORT_NOT_LATEST"));
        assertThat(regenerationJobs(seed.folderId())).isEmpty();

        // 최신(2회독, q1 AGAIN → 약점 A1)은 가능
        detail(seed.token(), secondReportId)
                .andExpect(jsonPath("$.regenerate").value("PREMIUM"));
        regenerate(seed.token(), secondReportId).andExpect(status().isAccepted());
    }

    @Test
    void 진행_중_회독은_최신_판정에서_제외된다() throws Exception {
        Seed seed = seedRegenerableCycle("sub-regen-in-progress-excluded");
        folderReportRepository.save(FolderReport.start(seed.folderId(), 2, Instant.now()));

        detail(seed.token(), seed.reportId())
                .andExpect(jsonPath("$.regenerate").value("PREMIUM"));
        regenerate(seed.token(), seed.reportId()).andExpect(status().isAccepted());
    }

    // §F-2(순차): 같은 리포트로 두 번 부르면 두 번째는 409, 잡은 하나만.
    @Test
    void 같은_리포트로_두_번_재생성하면_두_번째는_409_REPORT_ALREADY_REGENERATED이고_잡은_하나만_생긴다() throws Exception {
        Seed seed = seedRegenerableCycle("sub-regen-twice");

        regenerateAccepted(seed.token(), seed);
        regenerate(seed.token(), seed.reportId())
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("REPORT_ALREADY_REGENERATED"));

        assertThat(regenerationJobs(seed.folderId())).hasSize(1);
        detail(seed.token(), seed.reportId())
                .andExpect(jsonPath("$.regenerate").value("UNAVAILABLE"))
                .andExpect(jsonPath("$.regenerationJobId").value(nullValue()));
    }

    @Test
    void 재생성_뒤_옛_세트로_완료된_리포트는_최신이라도_UNAVAILABLE이고_POST는_409_REPORT_ALREADY_REGENERATED다() throws Exception {
        Seed seed = seedRegenerableCycle("sub-regen-stale-latest");
        regenerateAccepted(seed.token(), seed);
        LocalDateTime regeneratedAt = regeneratedAtUtc(seed.folderId());

        // 잡 도는 중 옛 세트로 2회독을 끝낸 상황 — completed_at <= regenerated_at
        Instant staleCompletedAt = utc(regeneratedAt).minus(Duration.ofSeconds(1));
        saveLog(seed.quizzes().get(0).getId(), Grade.AGAIN, staleCompletedAt.minus(Duration.ofMinutes(1)),
                wrongChoiceOf(seed.quizzes().get(0)));
        FolderReport stale = FolderReport.start(seed.folderId(), 2, staleCompletedAt.minus(Duration.ofMinutes(2)))
                .complete(staleCompletedAt);
        folderReportRepository.save(stale);

        detail(seed.token(), stale.getId())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.regenerate").value("UNAVAILABLE"));
        regenerate(seed.token(), stale.getId())
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("REPORT_ALREADY_REGENERATED"));
        assertThat(regenerationJobs(seed.folderId())).hasSize(1);
    }

    @Test
    void 리포트_창에_오답이_없으면_UNAVAILABLE이고_POST는_409_NO_WEAK_CONCEPTS다() throws Exception {
        Seed seed = seedRegenerableCycle("sub-regen-no-weak");
        makeAllCorrect(seed);

        detail(seed.token(), seed.reportId())
                .andExpect(jsonPath("$.regenerate").value("UNAVAILABLE"));
        regenerate(seed.token(), seed.reportId())
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("NO_WEAK_CONCEPTS"));
        assertThat(regenerationJobs(seed.folderId())).isEmpty();
        assertThat(regenerationJobId(seed.folderId())).isNull();
    }

    @Test
    void 개념이_없는_퀴즈의_오답은_약점으로_세지_않는다() throws Exception {
        Seed seed = seedRegenerableCycle("sub-regen-wrong-without-concept");
        jdbcTemplate.update("UPDATE quiz SET concept_id = NULL WHERE quiz_id = ?", seed.quizzes().get(1).getId());

        detail(seed.token(), seed.reportId())
                .andExpect(jsonPath("$.regenerate").value("UNAVAILABLE"));
        regenerate(seed.token(), seed.reportId())
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("NO_WEAK_CONCEPTS"));
    }

    @Test
    void 진행_중_재생성_잡이_있으면_regenerationJobId를_주고_POST는_409_REGENERATION_IN_PROGRESS다() throws Exception {
        Seed seed = seedRegenerableCycle("sub-regen-running");
        String runningJobId = insertRunningRegenerationJob(subjectOf(seed.token()), seed.folderId(), seed.reportId());

        detail(seed.token(), seed.reportId())
                .andExpect(jsonPath("$.regenerate").value("PREMIUM"))
                .andExpect(jsonPath("$.regenerationJobId").value(runningJobId));
        regenerate(seed.token(), seed.reportId())
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("REGENERATION_IN_PROGRESS"));

        assertThat(regenerationJobs(seed.folderId())).hasSize(1);
        assertThat(regenerationJobId(seed.folderId())).isEqualTo(runningJobId);
    }

    @Test
    void 끝난_재생성_잡은_선점을_풀어_같은_폴더의_다음_리포트에서_다시_재생성할_수_있다() throws Exception {
        Seed seed = seedRegenerableCycle("sub-regen-next-cycle");
        regenerateAccepted(seed.token(), seed);
        LocalDateTime regeneratedAt = regeneratedAtUtc(seed.folderId());

        // 새 세트로 2회독 완료(regenerated_at 이후) — 첫 새 퀴즈를 틀렸다
        List<String> newQuizIds = activeConceptQuizIds(seed.folderId());
        Instant after = utc(regeneratedAt).plus(Duration.ofHours(1));
        saveLog(newQuizIds.get(0), Grade.AGAIN, after, null);
        for (int i = 1; i < newQuizIds.size(); i++) {
            saveLog(newQuizIds.get(i), Grade.GOOD, after.plusSeconds(i), null);
        }
        FolderReport second = FolderReport.start(seed.folderId(), 2, after, utc(regeneratedAt))
                .complete(after.plus(Duration.ofHours(1)));
        folderReportRepository.save(second);

        detail(seed.token(), second.getId())
                .andExpect(jsonPath("$.regenerate").value("PREMIUM"));
        regenerate(seed.token(), second.getId()).andExpect(status().isAccepted());
        assertThat(regenerationJobs(seed.folderId())).hasSize(2);
    }

    // ===== §C·§F-6 권한 =====

    @Test
    void 무료_회원은_체험하지_않은_리포트에서_LOCKED이고_POST는_403_PREMIUM_REQUIRED다() throws Exception {
        Seed seed = seedFreeRegenerableCycle("sub-regen-free-locked");

        detail(seed.token(), seed.reportId())
                .andExpect(jsonPath("$.access").value("TEASER"))
                .andExpect(jsonPath("$.regenerate").value("LOCKED"))
                .andExpect(jsonPath("$.regenerationJobId").value(nullValue()));
        regenerate(seed.token(), seed.reportId())
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("PREMIUM_REQUIRED"));

        assertThat(regenerationJobs(seed.folderId())).isEmpty();
        assertThat(isDeleted(seed.quizzes().get(0).getId())).isFalse();
    }

    @Test
    void 무료_회원은_체험한_리포트에서만_FREE_TRIAL이고_성공_뒤에는_UNAVAILABLE이다() throws Exception {
        Seed seed = seedFreeRegenerableCycle("sub-regen-free-trial");
        String memberId = subjectOf(seed.token());
        freeTrial(seed.token(), seed.reportId()).andExpect(status().isOk());

        detail(seed.token(), seed.reportId())
                .andExpect(jsonPath("$.access").value("FULL"))
                .andExpect(jsonPath("$.regenerate").value("FREE_TRIAL"));
        assertThat(freeTrialRegeneratedAt(memberId)).isNull();

        regenerateAccepted(seed.token(), seed);

        assertThat(freeTrialRegeneratedAt(memberId)).isNotNull();
        detail(seed.token(), seed.reportId())
                .andExpect(jsonPath("$.regenerate").value("UNAVAILABLE"));
        regenerate(seed.token(), seed.reportId())
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("REPORT_ALREADY_REGENERATED"));
    }

    @Test
    void 무료_회원의_체험_리포트가_아닌_다른_폴더_리포트는_LOCKED다() throws Exception {
        Seed trial = seedFreeRegenerableCycle("sub-regen-free-other-folder");
        Seed other = seedCompletedCycle(trial.token(), "두번째폴더", Instant.parse("2026-10-20T00:00:00Z"));
        alignSourceText(other.folderId());
        freeTrial(trial.token(), trial.reportId()).andExpect(status().isOk());

        detail(trial.token(), other.reportId())
                .andExpect(jsonPath("$.access").value("TEASER"))
                .andExpect(jsonPath("$.regenerate").value("LOCKED"));
        regenerate(trial.token(), other.reportId())
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("PREMIUM_REQUIRED"));
        detail(trial.token(), trial.reportId())
                .andExpect(jsonPath("$.regenerate").value("FREE_TRIAL"));
    }

    @Test
    void 프리미엄을_해지하면_LOCKED이고_POST는_403_PREMIUM_REQUIRED다() throws Exception {
        Seed seed = seedRegenerableCycle("sub-regen-downgrade");
        detail(seed.token(), seed.reportId()).andExpect(jsonPath("$.regenerate").value("PREMIUM"));

        giveSubscription(subjectOf(seed.token()), Instant.now().minus(Duration.ofDays(1)));

        detail(seed.token(), seed.reportId())
                .andExpect(jsonPath("$.access").value("TEASER"))
                .andExpect(jsonPath("$.regenerate").value("LOCKED"));
        regenerate(seed.token(), seed.reportId())
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("PREMIUM_REQUIRED"));
    }

    @Test
    void TEASER_상세에도_regenerate와_regenerationJobId가_있다() throws Exception {
        Seed seed = seedFreeRegenerableCycle("sub-regen-teaser-field");
        String secondReportId = seedSecondCycle(seed);

        String body = detail(seed.token(), secondReportId)
                .andExpect(jsonPath("$.access").value("TEASER"))
                .andExpect(jsonPath("$.regenerate").value("LOCKED"))
                .andReturn().getResponse().getContentAsString();
        Map<String, Object> json = JsonPath.read(body, "$");
        assertThat(json).containsKey("regenerationJobId");
        assertThat(json.get("regenerationJobId")).isNull();
    }

    // ===== 교체 의미론(§B) =====

    @Test
    void 성공하면_옛_개념_퀴즈는_soft_delete되고_새_퀴즈가_폴더_개념에_붙는다() throws Exception {
        Seed seed = seedRegenerableCycle("sub-regen-swap");
        List<String> oldIds = seed.quizzes().stream().map(Quiz::getId).toList();
        int oldLogs = oldIds.stream().mapToInt(this::reviewLogCount).sum();
        assertThat(regeneratedAt(seed.folderId())).isNull();

        regenerateAccepted(seed.token(), seed);

        // 옛 퀴즈 전부 soft-delete, review_log 는 그대로
        for (String oldId : oldIds) {
            assertThat(isDeleted(oldId)).as("옛 퀴즈 soft-delete: %s", oldId).isTrue();
        }
        assertThat(oldIds.stream().mapToInt(this::reviewLogCount).sum()).isEqualTo(oldLogs);
        // 새 세트: 1 ≤ 개수 ≤ 2W + 정상(=5, 상한 없음 — §F-1 개정), 전부 폴더 개념에 붙어 있다
        List<String> newIds = activeConceptQuizIds(seed.folderId());
        assertThat(newIds).isNotEmpty().hasSizeLessThanOrEqualTo(5).doesNotContainAnyElementsOf(oldIds);
        assertThat(countActiveQuizzes(seed.folderId())).isEqualTo(newIds.size());
        List<String> conceptIds = folderConceptIds(seed.folderId());
        for (String newId : newIds) {
            assertThat(conceptIds).contains(conceptIdOf(newId));
        }
        assertThat(regeneratedAt(seed.folderId())).isNotNull();
    }

    @Test
    void 개념_없는_구_퀴즈는_교체_대상이_아니라_그대로_남고_N에서도_빠진다() throws Exception {
        Seed seed = seedRegenerableCycle("sub-regen-legacy-null-concept");
        String legacyId = seed.quizzes().get(3).getId(); // q4(정답) 개념을 뗀다 → N=3, 배분은 약점 2 + 정상 2 = 4
        jdbcTemplate.update("UPDATE quiz SET concept_id = NULL, topic_id = NULL WHERE quiz_id = ?", legacyId);

        regenerateAccepted(seed.token(), seed);

        assertThat(isDeleted(legacyId)).isFalse();
        for (int i = 0; i < 3; i++) {
            assertThat(isDeleted(seed.quizzes().get(i).getId())).isTrue();
        }
        List<String> newIds = activeConceptQuizIds(seed.folderId());
        assertThat(newIds).isNotEmpty().hasSizeLessThanOrEqualTo(4).doesNotContain(legacyId);
        assertThat(countActiveQuizzes(seed.folderId())).isEqualTo(newIds.size() + 1);
    }

    @Test
    void 교체_뒤_soft_delete된_퀴즈로_채점하면_409이고_review_log가_남지_않는다() throws Exception {
        Seed seed = seedRegenerableCycle("sub-regen-grade-deleted");
        String oldId = seed.quizzes().get(0).getId();
        regenerateAccepted(seed.token(), seed);
        int logsBefore = reviewLogCount(oldId);

        attempt(seed.token(), oldId, Grade.GOOD).andExpect(status().isConflict());
        complete(seed.token(), oldId, Grade.GOOD).andExpect(status().isConflict());

        assertThat(reviewLogCount(oldId)).isEqualTo(logsBefore);
    }

    // §F-4: 옛 리포트 집계는 is_deleted 를 거르지 않는다 → 재생성 전과 같다.
    @Test
    void 재생성_뒤에도_옛_리포트_상세의_집계와_문항은_그대로다() throws Exception {
        Seed seed = seedRegenerableCycle("sub-regen-old-report-intact");
        String before = detail(seed.token(), seed.reportId())
                .andExpect(jsonPath("$.access").value("FULL"))
                .andExpect(jsonPath("$.totalCount").value(4))
                .andExpect(jsonPath("$.correctCount").value(3))
                .andReturn().getResponse().getContentAsString();

        regenerateAccepted(seed.token(), seed);

        String after = detail(seed.token(), seed.reportId())
                .andExpect(jsonPath("$.access").value("FULL"))
                .andReturn().getResponse().getContentAsString();
        assertThat((Object) JsonPath.read(after, "$.totalCount")).isEqualTo(JsonPath.read(before, "$.totalCount"));
        assertThat((Object) JsonPath.read(after, "$.correctCount")).isEqualTo(JsonPath.read(before, "$.correctCount"));
        assertThat((Object) JsonPath.read(after, "$.topics")).isEqualTo(JsonPath.read(before, "$.topics"));
        assertThat((Object) JsonPath.read(after, "$.quizResults")).isEqualTo(JsonPath.read(before, "$.quizResults"));
        assertThat((Object) JsonPath.read(after, "$.habit")).isEqualTo(JsonPath.read(before, "$.habit"));
    }

    // §F-5: 재생성 전에 풀던 바퀴 풀이는 새 바퀴 period_start·집계에 들어가지 않는다.
    @Test
    void 재생성_전에_풀던_바퀴_풀이는_새_바퀴의_기간_시작과_집계에_들어가지_않는다() throws Exception {
        Seed seed = seedRegenerableCycle("sub-regen-cycle-boundary");
        String oldQuizId = seed.quizzes().get(0).getId();

        // 1회독 완료 뒤 옛 세트로 2회독을 시작해 두었다(진행 중 행 생성)
        attempt(seed.token(), oldQuizId, Grade.GOOD).andExpect(status().isNoContent());
        assertThat(inProgressReportCount(seed.folderId())).isEqualTo(1);
        LocalDateTime preRegenSolvedAt = jdbcTemplate.queryForObject(
                "SELECT MAX(reviewed_at) FROM review_log WHERE quiz_id = ?", LocalDateTime.class, oldQuizId);

        regenerateAccepted(seed.token(), seed);

        // 교체 트랜잭션이 진행 중 행을 지웠다
        assertThat(inProgressReportCount(seed.folderId())).isZero();
        LocalDateTime regeneratedAt = regeneratedAtUtc(seed.folderId());
        assertThat(regeneratedAt).isNotNull();

        // 새 세트를 전부 풀어 2회독을 끝낸다 — reviewed_at(초 절삭)이 regenerated_at 뒤에 오도록 1초 넘게 기다린다
        Thread.sleep(1500);
        List<String> newIds = activeConceptQuizIds(seed.folderId());
        for (String newId : newIds) {
            attempt(seed.token(), newId, Grade.GOOD).andExpect(status().isNoContent());
        }

        Map<String, Object> cycle2 = jdbcTemplate.queryForMap(
                "SELECT report_id, period_start FROM folder_report "
                        + "WHERE folder_id = ? AND cycle_no = 2 AND completed_at IS NOT NULL", seed.folderId());
        LocalDateTime periodStart = jdbcTemplate.queryForObject(
                "SELECT period_start FROM folder_report WHERE report_id = ?", LocalDateTime.class,
                cycle2.get("report_id"));
        assertThat(periodStart).isAfter(regeneratedAt).isAfter(preRegenSolvedAt);

        String body = detail(seed.token(), (String) cycle2.get("report_id"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.access").value("FULL"))
                .andExpect(jsonPath("$.totalCount").value(newIds.size()))
                .andExpect(jsonPath("$.correctCount").value(newIds.size()))
                .andReturn().getResponse().getContentAsString();
        List<String> resultQuizIds = JsonPath.read(body, "$.quizResults[*].quizId");
        assertThat(resultQuizIds).doesNotContain(oldQuizId).containsExactlyInAnyOrderElementsOf(newIds);
    }

    // DEV-634 N1: 트래커가 폴더 상태를 읽은 뒤 재생성이 커밋되면 stale(NULL) 스냅샷의 진행 중 행이 남는다 — 다음 채점이 치유한다.
    @Test
    void 재생성_전에_시작된_stale_진행_중_리포트는_다음_채점에서_새_스냅샷으로_교체된다() throws Exception {
        Seed seed = seedRegenerableCycle("sub-regen-stale-in-progress");
        regenerateAccepted(seed.token(), seed);
        LocalDateTime regeneratedAt = regeneratedAtUtc(seed.folderId());
        assertThat(regeneratedAt).isNotNull();
        assertThat(inProgressReportCount(seed.folderId())).isZero();

        // 경쟁의 결과를 재현 — 재생성 시각보다 이른 period_start 와 NULL 스냅샷의 진행 중 2회독 행
        String staleId = "stale-report-000000000000000001";
        jdbcTemplate.update("INSERT INTO folder_report (report_id, folder_id, cycle_no, period_start, completed_at, "
                        + "read_at, regenerated_at) SELECT ?, ?, 2, DATE_ADD(MAX(completed_at), INTERVAL 1 HOUR), "
                        + "NULL, NULL, NULL FROM folder_report WHERE folder_id = ?",
                staleId, seed.folderId(), seed.folderId());
        assertThat(inProgressReportCount(seed.folderId())).isEqualTo(1);

        Thread.sleep(1500);
        String newQuizId = activeConceptQuizIds(seed.folderId()).get(0);
        attempt(seed.token(), newQuizId, Grade.GOOD).andExpect(status().isNoContent());

        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT report_id, period_start, regenerated_at FROM folder_report "
                        + "WHERE folder_id = ? AND completed_at IS NULL", seed.folderId());
        assertThat(rows).hasSize(1);
        Map<String, Object> row = rows.get(0);
        assertThat(row.get("report_id")).isNotEqualTo(staleId);
        assertThat(jdbcTemplate.queryForObject("SELECT regenerated_at FROM folder_report WHERE report_id = ?",
                LocalDateTime.class, row.get("report_id"))).isEqualTo(regeneratedAt);
        assertThat(jdbcTemplate.queryForObject("SELECT period_start FROM folder_report WHERE report_id = ?",
                LocalDateTime.class, row.get("report_id"))).isAfter(regeneratedAt);
    }

    // §4.10-4: 두 번째 재생성 뒤에도 재생성#1 뒤 회독(2회독)의 리포트는 그대로다 — 창 하한이 리포트별 스냅샷이라
    // 1회독 완료~재생성#1 사이의 옛 세트 풀이가 2회독으로 새지 않는다.
    @Test
    void 두_번째_재생성_뒤에도_앞_회독_리포트들의_상세는_그대로다() throws Exception {
        Seed seed = seedRegenerableCycle("sub-regen-second-intact");
        // 1회독 완료 뒤 옛 세트 풀이(진행 중 2회독 행 생성 → 재생성이 지운다)
        attempt(seed.token(), seed.quizzes().get(0).getId(), Grade.GOOD).andExpect(status().isNoContent());
        attempt(seed.token(), seed.quizzes().get(2).getId(), Grade.GOOD).andExpect(status().isNoContent());
        String cycle1Before = detailBody(seed.token(), seed.reportId());

        regenerateAccepted(seed.token(), seed);

        // 새 세트로 2회독 완료 — 첫 새 퀴즈를 틀려 2회독 리포트에서도 재생성할 수 있게 한다
        Thread.sleep(1500);
        List<String> newIds = activeConceptQuizIds(seed.folderId());
        attempt(seed.token(), newIds.get(0), Grade.AGAIN).andExpect(status().isNoContent());
        for (int i = 1; i < newIds.size(); i++) {
            attempt(seed.token(), newIds.get(i), Grade.GOOD).andExpect(status().isNoContent());
        }
        String cycle2Id = jdbcTemplate.queryForObject("SELECT report_id FROM folder_report "
                + "WHERE folder_id = ? AND cycle_no = 2 AND completed_at IS NOT NULL", String.class, seed.folderId());
        String cycle2Before = detailBody(seed.token(), cycle2Id);
        assertThat((Integer) JsonPath.read(cycle2Before, "$.totalCount")).isEqualTo(newIds.size());

        Thread.sleep(1500);
        regenerate(seed.token(), cycle2Id).andExpect(status().isAccepted());
        assertThat(regenerationJobs(seed.folderId())).hasSize(2);

        String cycle2After = detailBody(seed.token(), cycle2Id);
        String cycle1After = detailBody(seed.token(), seed.reportId());
        for (String path : List.of("$.totalCount", "$.correctCount", "$.topics", "$.quizResults", "$.habit")) {
            assertThat((Object) JsonPath.read(cycle2After, path)).as("2회독 %s", path)
                    .isEqualTo(JsonPath.read(cycle2Before, path));
            assertThat((Object) JsonPath.read(cycle1After, path)).as("1회독 %s", path)
                    .isEqualTo(JsonPath.read(cycle1Before, path));
        }
    }

    private String detailBody(String token, String reportId) throws Exception {
        return detail(token, reportId)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.access").value("FULL"))
                .andReturn().getResponse().getContentAsString();
    }

    // §F-7·§G: 크레딧 0, 빌링 미호출.
    @Test
    void 재생성은_크레딧_잔액과_거래_내역을_바꾸지_않는다() throws Exception {
        Seed seed = seedRegenerableCycle("sub-regen-no-credit");
        String memberId = subjectOf(seed.token());
        int balanceBefore = creditBalance(memberId);
        int transactionsBefore = creditTransactionCount(memberId);

        regenerateAccepted(seed.token(), seed);

        assertThat(creditBalance(memberId)).isEqualTo(balanceBefore);
        assertThat(creditTransactionCount(memberId)).isEqualTo(transactionsBefore);
    }

    // ===== §F-3 실패한 잡은 아무것도 바꾸지 않는다 =====

    @Test
    void LLM이_실패하면_잡은_FAILED이고_폴더_regenerated_at_선점_모두_그대로다() throws Exception {
        Seed seed = seedRegenerableCycle("sub-regen-llm-failure");
        stubLlmFailure();

        String jobId = regenerateAccepted(seed.token(), seed);

        job(seed.token(), jobId)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("FAILED"));
        for (Quiz quiz : seed.quizzes()) {
            assertThat(isDeleted(quiz.getId())).isFalse();
        }
        assertThat(countActiveQuizzes(seed.folderId())).isEqualTo(4);
        assertThat(regeneratedAt(seed.folderId())).isNull();
        assertThat(regenerationJobId(seed.folderId())).as("실패 잡은 선점을 NULL 로 되돌린다").isNull();
        detail(seed.token(), seed.reportId())
                .andExpect(jsonPath("$.regenerate").value("PREMIUM"))
                .andExpect(jsonPath("$.regenerationJobId").value(nullValue()));

        // 실패했으니 다시 시도할 수 있다
        stubLlmQuizzes(DEFAULT_REGENERATED);
        regenerate(seed.token(), seed.reportId()).andExpect(status().isAccepted());
        assertThat(regenerationJobs(seed.folderId())).hasSize(2);
    }

    @Test
    void 무료_체험_리포트의_재생성이_실패하면_report_free_trial은_그대로고_다시_FREE_TRIAL이다() throws Exception {
        Seed seed = seedFreeRegenerableCycle("sub-regen-free-failure");
        String memberId = subjectOf(seed.token());
        freeTrial(seed.token(), seed.reportId()).andExpect(status().isOk());
        stubLlmFailure();

        String jobId = regenerateAccepted(seed.token(), seed);

        job(seed.token(), jobId).andExpect(jsonPath("$.status").value("FAILED"));
        assertThat(freeTrialRegeneratedAt(memberId)).isNull();
        assertThat(regeneratedAt(seed.folderId())).isNull();
        detail(seed.token(), seed.reportId())
                .andExpect(jsonPath("$.regenerate").value("FREE_TRIAL"));
    }

    @Test
    void 새_문항이_0개면_잡은_REGENERATION_EMPTY로_FAILED이고_폴더는_무손상이다() throws Exception {
        Seed seed = seedRegenerableCycle("sub-regen-empty");
        stubLlmEmpty();

        String jobId = regenerateAccepted(seed.token(), seed);

        job(seed.token(), jobId)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("FAILED"))
                .andExpect(jsonPath("$.failureCode").value("REGENERATION_EMPTY"));
        for (Quiz quiz : seed.quizzes()) {
            assertThat(isDeleted(quiz.getId())).isFalse();
        }
        assertThat(countActiveQuizzes(seed.folderId())).isEqualTo(4);
        assertThat(regeneratedAt(seed.folderId())).isNull();
        assertThat(regenerationJobId(seed.folderId())).isNull();
        assertThat(regenerationJobs(seed.folderId())).hasSize(1);
        assertThat(regenerationJobs(seed.folderId()).get(0).get("failure_code")).isEqualTo("REGENERATION_EMPTY");
    }

    // 교체 트랜잭션 마지막 단계(무료 체험 소비)가 실패 → soft-delete·새 퀴즈·regenerated_at·잡 SUCCEEDED 모두 되돌아간다
    @Test
    void 교체_트랜잭션이_중간에_실패하면_폴더_regenerated_at_무료체험_선점_모두_그대로다() throws Exception {
        Seed seed = seedFreeRegenerableCycle("sub-regen-commit-rollback");
        String memberId = subjectOf(seed.token());
        freeTrial(seed.token(), seed.reportId()).andExpect(status().isOk());
        failableFreeTrial.failNextMarkRegenerated = true;

        String jobId = regenerateAccepted(seed.token(), seed);

        job(seed.token(), jobId)
                .andExpect(jsonPath("$.status").value("FAILED"))
                .andExpect(jsonPath("$.folderId").value(nullValue()));
        for (Quiz quiz : seed.quizzes()) {
            assertThat(isDeleted(quiz.getId())).as("옛 퀴즈 복구: %s", quiz.getId()).isFalse();
        }
        assertThat(countActiveQuizzes(seed.folderId())).isEqualTo(4);
        assertThat(regeneratedAt(seed.folderId())).isNull();
        assertThat(regenerationJobId(seed.folderId())).isNull();
        assertThat(freeTrialRegeneratedAt(memberId)).isNull();
        assertThat(jdbcTemplate.queryForObject("SELECT status FROM quiz_generation_job WHERE job_id = ?",
                String.class, jobId)).isEqualTo("FAILED");

        regenerate(seed.token(), seed.reportId()).andExpect(status().isAccepted());
    }

    // 주제 A 는 성공하고 주제 B 의 생성 호출이 깨진 JSON 을 받는다 → 부분 교체 없이 전체 FAILED.
    // 5문항 시드라 호출 순서가 고정된다: 주제A 약점 → 주제A 정상 → 주제B 정상(동기 실행기, 주제 seq 순)
    @Test
    void topic_하나가_실패하면_전체_FAILED이고_폴더는_무손상이다() throws Exception {
        Seed seed = seedRegenerableCycleWithExtraQuiz("sub-regen-topic-failure");
        String valid = fakeLlm().structuredResponses.get(GENERATE_SCHEMA).peekFirst();
        fakeLlm().structuredResponses.put(GENERATE_SCHEMA,
                new java.util.ArrayDeque<>(List.of(valid, valid, "not json")));

        String jobId = regenerateAccepted(seed.token(), seed);

        assertThat(generateUserPrompts()).as("주제B 호출까지 갔다").hasSize(3);
        job(seed.token(), jobId)
                .andExpect(jsonPath("$.status").value("FAILED"))
                .andExpect(jsonPath("$.failureCode").value(org.hamcrest.Matchers.not("REGENERATION_EMPTY")));
        for (Quiz quiz : seed.quizzes()) {
            assertThat(isDeleted(quiz.getId())).isFalse();
        }
        assertThat(countActiveQuizzes(seed.folderId())).isEqualTo(5);
        assertThat(regeneratedAt(seed.folderId())).isNull();
        assertThat(regenerationJobId(seed.folderId())).isNull();
    }

    // ===== §G VOCAB 트랙 =====

    @Test
    void VOCAB_트랙은_LLM_없이_약점_단어를_이전과_반대_방향_1문항으로_재생성한다() throws Exception {
        String token = login("sub-regen-vocab");
        String memberId = subjectOf(token);
        giveSubscription(memberId, Instant.now().plus(Duration.ofDays(30)));
        VocabSeed seed = seedVocabCycle(memberId);
        stubLlmFailure(); // LLM 을 부르면 실패한다 — VOCAB 은 템플릿만 써야 성공한다

        String jobId = regenerate(token, seed.reportId())
                .andExpect(status().isAccepted())
                .andReturn().getResponse().getContentAsString();
        job(token, JsonPath.read(jobId, "$.jobId"))
                .andExpect(jsonPath("$.status").value("SUCCEEDED"));

        for (String oldId : seed.oldQuizIds()) {
            assertThat(isDeleted(oldId)).isTrue();
        }
        List<String> newIds = activeConceptQuizIds(seed.folderId());
        assertThat(newIds).isNotEmpty().hasSizeLessThanOrEqualTo(4);
        // 약점 단어 apple: 옛 문항은 단어→뜻(정답 '사과'), 새 문항은 뜻→단어(정답 'apple') 1개
        List<String> appleQuizIds = newIds.stream()
                .filter(id -> seed.weakConceptId().equals(conceptIdOf(id))).toList();
        assertThat(appleQuizIds).hasSize(1);
        assertThat(answerOf(appleQuizIds.get(0))).isEqualTo("apple");
    }

    record VocabSeed(String folderId, String reportId, List<String> oldQuizIds, String weakConceptId) {
    }

    /** 단어장 폴더: 단어 4개, q1(apple, 단어→뜻) 만 AGAIN. 주제 knowledge_type = VOCAB. */
    private VocabSeed seedVocabCycle(String memberId) {
        QuizFolder folder = QuizFolder.create(memberId, "단어장",
                List.of(new QuizFolderSource("file-v", SourceType.FILE)),
                List.of(
                        new QuizCommand("'apple'의 뜻은?", "사과", List.of("사과", "바나나", "포도", "버스")),
                        new QuizCommand("뜻이 '바나나'인 단어는?", "banana", List.of("banana", "apple", "grape", "bus")),
                        new QuizCommand("'grape'의 뜻은?", "포도", List.of("포도", "사과", "바나나", "버스")),
                        new QuizCommand("뜻이 '버스'인 단어는?", "bus", List.of("bus", "apple", "banana", "grape"))))
                .folder();
        quizFolderRepository.save(folder);
        List<Quiz> quizzes = folder.getQuizzes();

        Topic topic = Topic.create(folder.getId(), "file-v", 0, "단어장",
                "apple 사과\nbanana 바나나\ngrape 포도\nbus 버스", KnowledgeType.VOCAB, Instant.now());
        topicRepository.saveAll(List.of(topic));
        Concept apple = concept(topic, quizzes.get(0), "apple", "사과");
        conceptRepository.saveAll(List.of(apple,
                concept(topic, quizzes.get(1), "banana", "바나나"),
                concept(topic, quizzes.get(2), "grape", "포도"),
                concept(topic, quizzes.get(3), "bus", "버스")));
        jdbcTemplate.update("UPDATE quiz SET topic_id = ? WHERE folder_id = ?", topic.getId(), folder.getId());

        saveLog(quizzes.get(0).getId(), Grade.AGAIN, Instant.parse("2026-10-06T01:00:00Z"), "바나나");
        saveLog(quizzes.get(1).getId(), Grade.GOOD, Instant.parse("2026-10-06T02:00:00Z"), null);
        saveLog(quizzes.get(2).getId(), Grade.GOOD, Instant.parse("2026-10-07T01:00:00Z"), null);
        saveLog(quizzes.get(3).getId(), Grade.GOOD, Instant.parse("2026-10-08T01:00:00Z"), null);
        FolderReport report = FolderReport.start(folder.getId(), 1, PERIOD_START).complete(COMPLETED_AT);
        folderReportRepository.save(report);
        return new VocabSeed(folder.getId(), report.getId(), quizzes.stream().map(Quiz::getId).toList(), apple.getId());
    }
}
