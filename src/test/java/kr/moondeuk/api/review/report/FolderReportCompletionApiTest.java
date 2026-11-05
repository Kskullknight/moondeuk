package kr.moondeuk.api.review.report;

import kr.moondeuk.api.review.quiz.domain.QuizCommand;
import kr.moondeuk.api.review.quiz.domain.QuizFolder;
import kr.moondeuk.api.review.quiz.domain.SourceType;
import kr.moondeuk.api.review.quiz.repository.QuizFolderRepository;
import kr.moondeuk.api.review.report.application.FolderReportTracker;
import kr.moondeuk.api.review.report.domain.FolderReport;
import kr.moondeuk.api.review.report.domain.FolderReportRepository;
import kr.moondeuk.api.review.reviewcard.domain.ReviewCard;
import kr.moondeuk.api.review.reviewcard.domain.ReviewCardState;
import kr.moondeuk.api.review.reviewcard.repository.ReviewCardRepository;
import kr.moondeuk.api.review.reviewlog.domain.Grade;
import kr.moondeuk.api.review.reviewlog.domain.ReviewLog;
import kr.moondeuk.api.review.reviewlog.domain.ReviewSource;
import kr.moondeuk.api.review.reviewlog.repository.ReviewLogRepository;
import kr.moondeuk.api.support.AbstractApiIntegrationTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

// DEV-631: 회독 완료 판정 — 회독 시작 이후 폴더의 (삭제 안 된) 모든 퀴즈가 1회 이상 풀리면
// folder_report가 완료된다. 판정은 채점 커밋 뒤 별도 트랜잭션(FolderReportTracker)에서 돈다.
class FolderReportCompletionApiTest extends AbstractApiIntegrationTest {

    @Autowired
    QuizFolderRepository quizFolderRepository;

    @Autowired
    ReviewCardRepository reviewCardRepository;

    @Autowired
    FolderReportRepository folderReportRepository;

    @Autowired
    FolderReportTracker folderReportTracker;

    @Autowired
    ReviewLogRepository reviewLogRepository;

    @Autowired
    JdbcTemplate jdbcTemplate;

    @Test
    void 회독_시작_이후_폴더의_모든_퀴즈가_풀리면_folder_report가_생성된다() throws Exception {
        String token = login("sub-cycle-complete");
        QuizFolder folder = seedFolder(subjectOf(token), 2);

        grade(token, folder.getQuizzes().get(0).getId());
        grade(token, folder.getQuizzes().get(1).getId());

        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT cycle_no, completed_at FROM folder_report WHERE folder_id = ?", folder.getId());
        assertThat(rows).hasSize(1);
        assertThat(rows.get(0).get("cycle_no")).isEqualTo(1);
        assertThat(rows.get(0).get("completed_at")).isNotNull();
    }

    @Test
    void 생성_중인_폴더는_지금까지_붙은_문항을_다_풀어도_회독이_완료되지_않는다() throws Exception {
        // 큐 경로(DEV-694)는 문항을 묶음마다 붙인다 — 생성이 끝나기 전 분모로 회독을 끝내면 남은 문항이 다음 회독으로 밀린다
        String token = login("sub-cycle-generating");
        QuizFolder folder = seedFolder(subjectOf(token), 2);
        jdbcTemplate.update("UPDATE quiz_folder SET generating_job_id = 'job-gen' WHERE folder_id = ?", folder.getId());

        grade(token, folder.getQuizzes().get(0).getId());
        grade(token, folder.getQuizzes().get(1).getId());

        Integer reports = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM folder_report WHERE folder_id = ? AND completed_at IS NOT NULL",
                Integer.class, folder.getId());
        assertThat(reports).isZero();
    }

    @Test
    void 일부_퀴즈만_풀리면_리포트가_생성되지_않는다() throws Exception {
        String token = login("sub-cycle-partial");
        QuizFolder folder = seedFolder(subjectOf(token), 2);

        grade(token, folder.getQuizzes().get(0).getId());

        Integer completed = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM folder_report WHERE folder_id = ? AND completed_at IS NOT NULL",
                Integer.class, folder.getId());
        assertThat(completed).isZero();
    }

    @Test
    void 회독_중_삭제된_퀴즈는_완료_판정에_요구되지_않는다() throws Exception {
        String token = login("sub-cycle-deleted");
        QuizFolder folder = seedFolder(subjectOf(token), 2);
        jdbcTemplate.update("UPDATE quiz SET is_deleted = 1 WHERE quiz_id = ?",
                folder.getQuizzes().get(1).getId());

        grade(token, folder.getQuizzes().get(0).getId());

        Integer completed = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM folder_report WHERE folder_id = ? AND completed_at IS NOT NULL",
                Integer.class, folder.getId());
        assertThat(completed).isEqualTo(1);
    }

    @Test
    void 퀴즈가_없는_폴더는_판정하지_않는다() throws Exception {
        String token = login("sub-cycle-empty");
        QuizFolder folder = seedFolder(subjectOf(token), 1);
        String quizId = folder.getQuizzes().get(0).getId();
        jdbcTemplate.update("UPDATE quiz SET is_deleted = 1 WHERE quiz_id = ?", quizId);

        folderReportTracker.track(quizId);

        Integer rows = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM folder_report WHERE folder_id = ?", Integer.class, folder.getId());
        assertThat(rows).isZero();
    }

    // DEV-659: 이후 회독도 직전 완료 시각이 아니라 그 회독의 첫 회독 풀이 시각부터 — 회독 사이 쉰 날은 기간이 아니다
    @Test
    void 이후_회독은_직전_완료_뒤_첫_회독_풀이_시각이_기간_시작이다() throws Exception {
        String token = login("sub-cycle-chain");
        QuizFolder folder = seedFolder(subjectOf(token), 2);
        Instant firstCompletedAt = Instant.parse("2026-10-10T03:00:00Z");
        saveCompletedCycle(folder, 1, Instant.parse("2026-10-01T00:00:00Z"), firstCompletedAt);

        grade(token, folder.getQuizzes().get(0).getId());

        FolderReport inProgress = folderReportRepository.findInProgress(folder.getId()).orElseThrow();
        assertThat(inProgress.getCycleNo()).isEqualTo(2);
        assertThat(inProgress.getPeriodStart()).isAfter(firstCompletedAt);
        assertThat(inProgress.getPeriodStart()).isEqualTo(cycleSolvedAtAfter(folder, firstCompletedAt));
    }

    @Test
    void 세_번째_회독도_직전_회독_완료_뒤_첫_풀이부터_시작한다() throws Exception {
        String token = login("sub-cycle-third");
        // 2회독부터는 무료면 TEASER(DEV-671)라 습관 지표가 빈다 — 기간 검증을 위해 프리미엄으로 본다
        givePremium(subjectOf(token));
        QuizFolder folder = seedFolder(subjectOf(token), 2);
        Instant now = Instant.now().truncatedTo(ChronoUnit.SECONDS);
        Instant secondCompletedAt = now.minus(6, ChronoUnit.DAYS);
        saveCompletedCycle(folder, 1, now.minus(12, ChronoUnit.DAYS), now.minus(9, ChronoUnit.DAYS));
        saveCompletedCycle(folder, 2, now.minus(8, ChronoUnit.DAYS), secondCompletedAt);
        Instant thirdFirstSolvedAt = now.minus(3, ChronoUnit.DAYS);
        saveCycleLog(folder.getQuizzes().get(0).getId(), thirdFirstSolvedAt);

        grade(token, folder.getQuizzes().get(1).getId());

        String reportId = jdbcTemplate.queryForObject(
                "SELECT report_id FROM folder_report WHERE folder_id = ? AND cycle_no = 3 AND completed_at IS NOT NULL",
                String.class, folder.getId());
        mockMvc.perform(get("/api/reviews/reports/" + reportId)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.periodStart").value(thirdFirstSolvedAt.toString()))
                .andExpect(jsonPath("$.totalCount").value(2))
                .andExpect(jsonPath("$.habit.periodDays").value(4))
                .andExpect(jsonPath("$.habit.solvedDays").value(2));
    }

    @Test
    void 회독_사이에_쉰_날은_습관_기간에_포함되지_않는다() throws Exception {
        String token = login("sub-cycle-rest-gap");
        // 2회독부터는 무료면 TEASER(DEV-671)라 습관 지표가 빈다 — 기간 검증을 위해 프리미엄으로 본다
        givePremium(subjectOf(token));
        QuizFolder folder = seedFolder(subjectOf(token), 2);
        Instant now = Instant.now().truncatedTo(ChronoUnit.SECONDS);
        saveCompletedCycle(folder, 1, now.minus(8, ChronoUnit.DAYS), now.minus(5, ChronoUnit.DAYS));
        saveCycleLog(folder.getQuizzes().get(0).getId(), now.minus(1, ChronoUnit.DAYS));

        grade(token, folder.getQuizzes().get(1).getId());

        String reportId = jdbcTemplate.queryForObject(
                "SELECT report_id FROM folder_report WHERE folder_id = ? AND cycle_no = 2 AND completed_at IS NOT NULL",
                String.class, folder.getId());
        mockMvc.perform(get("/api/reviews/reports/" + reportId)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.habit.periodDays").value(2))
                .andExpect(jsonPath("$.habit.solvedDays").value(2));
    }

    @Test
    void 이후_회독_판정은_여전히_직전_완료_시각_이후_풀이를_센다() throws Exception {
        String token = login("sub-cycle-window");
        QuizFolder folder = seedFolder(subjectOf(token), 2);
        Instant now = Instant.now().truncatedTo(ChronoUnit.SECONDS);
        Instant firstCompletedAt = now.minus(5, ChronoUnit.DAYS);
        saveCompletedCycle(folder, 1, now.minus(8, ChronoUnit.DAYS), firstCompletedAt);
        saveCycleLog(folder.getQuizzes().get(0).getId(), firstCompletedAt.minus(1, ChronoUnit.DAYS));

        grade(token, folder.getQuizzes().get(1).getId());

        FolderReport inProgress = folderReportRepository.findInProgress(folder.getId()).orElseThrow();
        assertThat(inProgress.getCycleNo()).isEqualTo(2);
    }

    @Test
    void 직전_완료와_같은_초의_풀이는_다음_회독_시작점이_되지_않는다() throws Exception {
        String token = login("sub-cycle-same-second");
        QuizFolder folder = seedFolder(subjectOf(token), 2);
        Instant firstCompletedAt = Instant.now().minus(2, ChronoUnit.DAYS).truncatedTo(ChronoUnit.SECONDS);
        saveCompletedCycle(folder, 1, firstCompletedAt.minus(3, ChronoUnit.DAYS), firstCompletedAt);
        saveCycleLog(folder.getQuizzes().get(0).getId(), firstCompletedAt);

        grade(token, folder.getQuizzes().get(1).getId());

        FolderReport inProgress = folderReportRepository.findInProgress(folder.getId()).orElseThrow();
        assertThat(inProgress.getCycleNo()).isEqualTo(2);
        assertThat(inProgress.getPeriodStart()).isAfter(firstCompletedAt);
    }

    @Test
    void 구채점_기록은_다음_회독_시작점이_되지_않는다() throws Exception {
        String token = login("sub-cycle-legacy-next");
        QuizFolder folder = seedFolder(subjectOf(token), 2);
        Instant now = Instant.now().truncatedTo(ChronoUnit.SECONDS);
        Instant firstCompletedAt = now.minus(5, ChronoUnit.DAYS);
        saveCompletedCycle(folder, 1, now.minus(8, ChronoUnit.DAYS), firstCompletedAt);
        Instant legacyAt = now.minus(2, ChronoUnit.DAYS);
        reviewLogRepository.save(ReviewLog.reconstitute(UUID.randomUUID().toString(),
                folder.getQuizzes().get(0).getId(), Grade.GOOD, 0, legacyAt, null, null));

        grade(token, folder.getQuizzes().get(0).getId());

        FolderReport inProgress = folderReportRepository.findInProgress(folder.getId()).orElseThrow();
        assertThat(inProgress.getPeriodStart()).isAfter(legacyAt);
        assertThat(inProgress.getPeriodStart()).isEqualTo(cycleSolvedAtAfter(folder, firstCompletedAt));
    }

    // DEV-659: 첫 회독은 출시 시각 설정값이 아니라 그 폴더의 첫 회독 풀이 시각부터
    @Test
    void 직전_리포트가_없으면_폴더의_첫_회독_풀이_시각이_기간_시작이다() throws Exception {
        String token = login("sub-cycle-first-solve");
        QuizFolder folder = seedFolder(subjectOf(token), 2);

        grade(token, folder.getQuizzes().get(0).getId());

        FolderReport inProgress = folderReportRepository.findInProgress(folder.getId()).orElseThrow();
        assertThat(inProgress.getPeriodStart()).isEqualTo(firstCycleSolvedAt(folder));
    }

    // 완료 조건: N일에 처음 풀고 N+1일에 한 바퀴를 끝내면 periodStart = 첫 풀이 시각, periodDays = 2
    @Test
    void 첫_회독_기간은_첫_풀이_날부터_완료_날까지다() throws Exception {
        String token = login("sub-cycle-period-days");
        givePremium(subjectOf(token)); // 무료는 체험 전 TEASER 라 habit 이 없다(DEV-671 후속)
        QuizFolder folder = seedFolder(subjectOf(token), 2);
        Instant yesterday = Instant.now().minus(1, ChronoUnit.DAYS).truncatedTo(ChronoUnit.SECONDS);
        saveCycleLog(folder.getQuizzes().get(0).getId(), yesterday);

        grade(token, folder.getQuizzes().get(1).getId());

        String reportId = jdbcTemplate.queryForObject(
                "SELECT report_id FROM folder_report WHERE folder_id = ? AND completed_at IS NOT NULL",
                String.class, folder.getId());
        mockMvc.perform(get("/api/reviews/reports/" + reportId)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.periodStart").value(yesterday.toString()))
                .andExpect(jsonPath("$.totalCount").value(2))
                .andExpect(jsonPath("$.habit.periodDays").value(2))
                .andExpect(jsonPath("$.habit.solvedDays").value(2));
    }

    // 구채점(source IS NULL) 기록은 회독 집합이 아니므로 첫 회독의 시작점도 되지 않는다(DEV-649 와 같은 기준)
    @Test
    void 구채점_기록은_첫_회독_시작점이_되지_않는다() throws Exception {
        String token = login("sub-cycle-legacy-log");
        QuizFolder folder = seedFolder(subjectOf(token), 2);
        Instant legacyAt = Instant.now().minus(2, ChronoUnit.DAYS).truncatedTo(ChronoUnit.SECONDS);
        reviewLogRepository.save(ReviewLog.reconstitute(UUID.randomUUID().toString(),
                folder.getQuizzes().get(0).getId(), Grade.GOOD, 0, legacyAt, null, null));

        grade(token, folder.getQuizzes().get(0).getId());

        FolderReport inProgress = folderReportRepository.findInProgress(folder.getId()).orElseThrow();
        assertThat(inProgress.getPeriodStart()).isAfter(legacyAt);
        assertThat(inProgress.getPeriodStart()).isEqualTo(firstCycleSolvedAt(folder));
    }

    private QuizFolder seedFolder(String memberId, int quizCount) {
        List<QuizCommand> commands = new java.util.ArrayList<>();
        for (int i = 0; i < quizCount; i++) {
            commands.add(new QuizCommand("질문" + i, "정답" + i,
                    List.of("정답" + i, "오답" + i + "-1", "오답" + i + "-2", "오답" + i + "-3")));
        }
        QuizFolder folder = QuizFolder.create(memberId, SourceType.FILE, "file-1", "폴더", commands).folder();
        quizFolderRepository.save(folder);
        folder.getQuizzes().forEach(quiz -> reviewCardRepository.save(ReviewCard.reconstitute(
                quiz.getId(), null, null, ReviewCardState.LEARNING,
                Instant.now().minus(1, ChronoUnit.DAYS), null)));
        return folder;
    }

    // reviewed_at 은 UTC 벽시계 timestamp — JVM 기본 타임존(KST)으로 읽히지 않게 LocalDateTime 으로 받아 UTC 로 해석
    private Instant firstCycleSolvedAt(QuizFolder folder) {
        return cycleSolvedAtAfter(folder, Instant.EPOCH);
    }

    private Instant cycleSolvedAtAfter(QuizFolder folder, Instant after) {
        return jdbcTemplate.queryForObject(
                "SELECT MIN(rl.reviewed_at) FROM review_log rl JOIN quiz q ON q.quiz_id = rl.quiz_id "
                        + "WHERE q.folder_id = ? AND rl.source IS NOT NULL AND rl.reviewed_at > ?",
                java.time.LocalDateTime.class, folder.getId(),
                java.time.LocalDateTime.ofInstant(after, java.time.ZoneOffset.UTC))
                .toInstant(java.time.ZoneOffset.UTC);
    }

    private void saveCompletedCycle(QuizFolder folder, int cycleNo, Instant periodStart, Instant completedAt) {
        folderReportRepository.save(FolderReport.start(folder.getId(), cycleNo, periodStart).complete(completedAt));
    }

    private void saveCycleLog(String quizId, Instant reviewedAt) {
        reviewLogRepository.save(ReviewLog.reconstitute(UUID.randomUUID().toString(), quizId, Grade.GOOD,
                0, reviewedAt, null, ReviewSource.APP));
    }

    // 회독 풀이(attempt)로 채점 — 구채점(complete)은 완료 판정에 세지 않는다(DEV-649)
    private void grade(String token, String quizId) throws Exception {
        mockMvc.perform(post("/api/reviews/cards/" + quizId + "/attempt")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"grade\":\"GOOD\",\"source\":\"APP\"}"))
                .andExpect(status().isNoContent());
    }

    private void givePremium(String memberId) {
        jdbcTemplate.update(
                "INSERT INTO member_subscription (member_id, entitlement, store, environment, expires_at, updated_at) "
                        + "VALUES (?, 'premium', 'APP_STORE', 'PRODUCTION', ?, ?)",
                memberId, Timestamp.from(Instant.now().plus(30, ChronoUnit.DAYS)), Timestamp.from(Instant.now()));
    }
}
