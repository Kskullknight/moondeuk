package kr.moondeuk.api.review.report;

import kr.moondeuk.api.review.quiz.domain.Quiz;
import kr.moondeuk.api.review.quiz.domain.QuizCommand;
import kr.moondeuk.api.review.quiz.domain.QuizFolder;
import kr.moondeuk.api.review.quiz.domain.SourceType;
import kr.moondeuk.api.review.quiz.repository.QuizFolderRepository;
import kr.moondeuk.api.review.report.domain.FolderReport;
import kr.moondeuk.api.review.report.domain.FolderReportRepository;
import kr.moondeuk.api.review.reviewlog.domain.Grade;
import kr.moondeuk.api.review.reviewlog.domain.ReviewLog;
import kr.moondeuk.api.review.reviewlog.domain.ReviewSource;
import kr.moondeuk.api.review.reviewlog.repository.ReviewLogRepository;
import kr.moondeuk.api.review.topic.domain.Concept;
import kr.moondeuk.api.review.topic.domain.KnowledgeType;
import kr.moondeuk.api.review.topic.domain.Topic;
import kr.moondeuk.api.review.topic.domain.ConceptRepository;
import kr.moondeuk.api.review.topic.domain.TopicRepository;
import kr.moondeuk.api.support.AbstractApiIntegrationTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.ResultActions;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * DEV-631: 리포트 조회 — 저장된 payload 없이 열 때 기간 내 review_log·quiz·topic·concept를 집계한다.
 *
 * <p>기본 시드: 주제 2개(각 개념·퀴즈 2개), 회독 기간 2026-10-05T00:00Z ~ 10-13T00:00Z(KST 9일).
 * 풀이: q1 정답(10-06), q2 오답(10-06), q3 정답(10-07), q4 정답(10-08) → 전체 4 중 3 정답,
 * 주제A 1/2 · 주제B 2/2, 풀이한 날 3일.
 */
class FolderReportQueryApiTest extends AbstractApiIntegrationTest {

    static final Instant PERIOD_START = Instant.parse("2026-10-05T00:00:00Z");
    static final Instant COMPLETED_AT = Instant.parse("2026-10-13T00:00:00Z");

    @Autowired
    QuizFolderRepository quizFolderRepository;

    @Autowired
    TopicRepository topicRepository;

    @Autowired
    ConceptRepository conceptRepository;

    @Autowired
    FolderReportRepository folderReportRepository;

    @Autowired
    ReviewLogRepository reviewLogRepository;

    @Autowired
    JdbcTemplate jdbcTemplate;

    @Test
    void 리포트_상세_집계가_기간_내_정답_오답_기록과_일치한다() throws Exception {
        Seed seed = seedCompletedCycle("sub-report-agg");

        detail(seed.token, seed.reportId)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.folderName").value("리포트폴더"))
                .andExpect(jsonPath("$.cycleNo").value(1))
                .andExpect(jsonPath("$.totalCount").value(4))
                .andExpect(jsonPath("$.correctCount").value(3))
                .andExpect(jsonPath("$.topics", hasSize(2)))
                .andExpect(jsonPath("$.quizResults", hasSize(4)))
                .andExpect(jsonPath("$.quizResults[?(@.correct == false)]", hasSize(1)));
    }

    @Test
    void 주제는_정답률_낮은_순으로_정렬된다() throws Exception {
        Seed seed = seedCompletedCycle("sub-report-sort");

        detail(seed.token, seed.reportId)
                .andExpect(jsonPath("$.topics[0].title").value("주제A"))
                .andExpect(jsonPath("$.topics[0].correctCount").value(1))
                .andExpect(jsonPath("$.topics[0].totalCount").value(2))
                .andExpect(jsonPath("$.topics[1].title").value("주제B"))
                .andExpect(jsonPath("$.topics[1].correctCount").value(2));
    }

    @Test
    void 같은_퀴즈를_여러_번_풀면_마지막_풀이가_정답_여부를_정한다() throws Exception {
        Seed seed = seedCompletedCycle("sub-report-last");
        // q3: 기간 내 정답(10-07) 뒤에 오답(10-09) — 마지막 풀이 기준으로 오답이어야 한다
        saveLog(seed.quizzes.get(2).getId(), Grade.AGAIN, Instant.parse("2026-10-09T01:00:00Z"),
                wrongChoiceOf(seed.quizzes.get(2)));

        detail(seed.token, seed.reportId)
                .andExpect(jsonPath("$.correctCount").value(2))
                .andExpect(jsonPath("$.quizResults[?(@.correct == false)]", hasSize(2)));
    }

    @Test
    void 틀린_퀴즈_결과에_선지전문과_내가_고른_오답이_포함된다() throws Exception {
        Seed seed = seedCompletedCycle("sub-report-weak");
        Quiz wrong = seed.quizzes.get(1);

        // 전체 결과(주제 정답률 낮은 순→질문 순)에서 질문2가 오답 — [1]이 그 카드다
        detail(seed.token, seed.reportId)
                .andExpect(jsonPath("$.quizResults[1].topicId").isNotEmpty())
                .andExpect(jsonPath("$.quizResults[1].correct").value(false))
                .andExpect(jsonPath("$.quizResults[1].name").value("개념A2"))
                .andExpect(jsonPath("$.quizResults[1].definition").value("정의A2"))
                .andExpect(jsonPath("$.quizResults[1].question").value(wrong.getQuestion()))
                .andExpect(jsonPath("$.quizResults[1].choices", hasSize(4)))
                .andExpect(jsonPath("$.quizResults[1].answerNumber").value(wrong.getAnswerNumber()))
                .andExpect(jsonPath("$.quizResults[1].selectedChoice").value(wrongChoiceOf(wrong)))
                .andExpect(jsonPath("$.quizResults[1].evidenceSentence").value("근거2"))
                .andExpect(jsonPath("$.quizResults[0].correct").value(true));
    }

    @Test
    void 삭제_표시된_퀴즈도_집계에_포함된다() throws Exception {
        Seed seed = seedCompletedCycle("sub-report-deleted");
        jdbcTemplate.update("UPDATE quiz SET is_deleted = 1 WHERE quiz_id = ?",
                seed.quizzes.get(3).getId());

        detail(seed.token, seed.reportId)
                .andExpect(jsonPath("$.totalCount").value(4))
                .andExpect(jsonPath("$.correctCount").value(3));
    }

    // 첫 회독은 폴더의 첫 회독 풀이부터라 "기간 전 풀이" 가 없다(DEV-659) — 경계는 2회독으로 검증한다.
    @Test
    void 기간_밖_풀이는_집계에서_제외된다() throws Exception {
        Seed seed = seedCompletedCycle("sub-report-window");
        String secondReportId = seedSecondCycle(seed);
        // 직전 완료 시각과 같은 초의 오답(직전 회독 몫), 완료 뒤 오답 — 2회독 집계에 영향 없어야 한다
        saveLog(seed.quizzes.get(1).getId(), Grade.AGAIN, COMPLETED_AT, wrongChoiceOf(seed.quizzes.get(1)));
        saveLog(seed.quizzes.get(1).getId(), Grade.AGAIN, Instant.parse("2026-10-21T00:00:00Z"),
                wrongChoiceOf(seed.quizzes.get(1)));

        detail(seed.token, secondReportId)
                .andExpect(jsonPath("$.correctCount").value(3))
                .andExpect(jsonPath("$.quizResults[?(@.correct == false)]", hasSize(1)));
    }

    // 첫 회독은 하한 없이 폴더의 모든 회독 풀이를 본다 — 시작 경쟁으로 periodStart 보다 이른 행이 있어도 포함
    @Test
    void 첫_회독은_periodStart_이전_회독_풀이도_집계한다() throws Exception {
        Seed seed = seedCompletedCycle("sub-report-first-unbounded");
        // q1 의 유일한 풀이(10-06)를 periodStart(10-05) 앞으로 옮긴다 — 그래도 4문제 중 3정답이어야 한다
        jdbcTemplate.update("UPDATE review_log SET reviewed_at = ? WHERE quiz_id = ?",
                java.sql.Timestamp.valueOf("2026-10-04 00:00:00"), seed.quizzes.get(0).getId());

        detail(seed.token, seed.reportId)
                .andExpect(jsonPath("$.totalCount").value(4))
                .andExpect(jsonPath("$.correctCount").value(3));
    }

    // 이후 회독도 집계 하한은 periodStart(그 회독의 첫 풀이)가 아니라 직전 완료 시각 — 첫 풀이 행이 exclusive 경계에 빠지지 않는다
    @Test
    void 이후_회독_집계는_periodStart가_아니라_직전_완료_시각부터다() throws Exception {
        Seed seed = seedCompletedCycle("sub-report-second-window");
        String secondReportId = seedSecondCycle(seed, Instant.parse("2026-10-15T01:00:00Z"));

        detail(seed.token, secondReportId)
                .andExpect(jsonPath("$.totalCount").value(4))
                .andExpect(jsonPath("$.habit.periodDays").value(6));
    }

    @Test
    void 습관_지표는_풀이한_날짜를_중복_없이_센다() throws Exception {
        Seed seed = seedCompletedCycle("sub-report-habit");

        // 10-06(2건)·10-07·10-08 → 3일, 기간 KST 10-05~10-13 → 9일
        detail(seed.token, seed.reportId)
                .andExpect(jsonPath("$.habit.solvedDays").value(3))
                .andExpect(jsonPath("$.habit.periodDays").value(9));
    }

    @Test
    void 습관_날짜별_풀이수는_기간_모든날짜를_KST로_채운다() throws Exception {
        Seed seed = seedCompletedCycle("sub-report-days-kst");
        // 10-07T16:00Z = KST 10-08 01:00 — UTC 날짜가 아니라 KST 날짜로 묶여야 한다
        saveLog(seed.quizzes.get(0).getId(), Grade.GOOD, Instant.parse("2026-10-07T16:00:00Z"), null);

        detail(seed.token, seed.reportId)
                .andExpect(jsonPath("$.habit.days", hasSize(9)))
                .andExpect(jsonPath("$.habit.days[0].date").value("2026-10-05"))
                .andExpect(jsonPath("$.habit.days[8].date").value("2026-10-13"))
                .andExpect(jsonPath("$.habit.days[2].solvedCount").value(1))
                .andExpect(jsonPath("$.habit.days[3].solvedCount").value(2));
    }

    @Test
    void 습관_안푼날은_0으로_포함된다() throws Exception {
        Seed seed = seedCompletedCycle("sub-report-days-zero");

        detail(seed.token, seed.reportId)
                .andExpect(jsonPath("$.habit.days[0].solvedCount").value(0))
                .andExpect(jsonPath("$.habit.days[4].solvedCount").value(0))
                .andExpect(jsonPath("$.habit.days[8].solvedCount").value(0));
    }

    @Test
    void 습관_같은날_여러번_풀면_풀이수에_모두_센다() throws Exception {
        Seed seed = seedCompletedCycle("sub-report-days-repeat");
        saveLog(seed.quizzes.get(0).getId(), Grade.AGAIN, Instant.parse("2026-10-06T03:00:00Z"),
                wrongChoiceOf(seed.quizzes.get(0)));

        // 10-06: q1·q2 + q1 재풀이 = 3
        detail(seed.token, seed.reportId)
                .andExpect(jsonPath("$.habit.days[1].date").value("2026-10-06"))
                .andExpect(jsonPath("$.habit.days[1].solvedCount").value(3));
    }

    @Test
    void 습관_회독풀이_기록만_센다() throws Exception {
        Seed seed = seedCompletedCycle("sub-report-days-cycle-only");
        reviewLogRepository.save(ReviewLog.reconstitute(UUID.randomUUID().toString(),
                seed.quizzes.get(0).getId(), Grade.GOOD, 0, Instant.parse("2026-10-09T01:00:00Z"), null, null));

        detail(seed.token, seed.reportId)
                .andExpect(jsonPath("$.habit.days[4].date").value("2026-10-09"))
                .andExpect(jsonPath("$.habit.days[4].solvedCount").value(0));
    }

    @Test
    void 첫_회독이면_이전_회독_수치가_null이다() throws Exception {
        Seed seed = seedCompletedCycle("sub-report-first");

        detail(seed.token, seed.reportId)
                .andExpect(jsonPath("$.previous").value(nullValue()))
                .andExpect(jsonPath("$.topics[0].prevCorrectCount").value(nullValue()));
    }

    @Test
    void 두번째_회독이면_이전_회독_수치가_포함된다() throws Exception {
        Seed seed = seedCompletedCycle("sub-report-second");
        String secondReportId = seedSecondCycle(seed);

        detail(seed.token, secondReportId)
                .andExpect(jsonPath("$.cycleNo").value(2))
                .andExpect(jsonPath("$.previous.cycleNo").value(1))
                .andExpect(jsonPath("$.previous.correctCount").value(3))
                .andExpect(jsonPath("$.previous.totalCount").value(4))
                .andExpect(jsonPath("$.topics[0].prevCorrectCount").value(1));
    }

    @Test
    void 리포트_열람_시_read_at이_갱신된다() throws Exception {
        Seed seed = seedCompletedCycle("sub-report-read");

        detail(seed.token, seed.reportId).andExpect(status().isOk());
        Object firstReadAt = jdbcTemplate.queryForMap(
                "SELECT read_at FROM folder_report WHERE report_id = ?", seed.reportId).get("read_at");
        assertThat(firstReadAt).isNotNull();

        detail(seed.token, seed.reportId).andExpect(status().isOk());
        Object secondReadAt = jdbcTemplate.queryForMap(
                "SELECT read_at FROM folder_report WHERE report_id = ?", seed.reportId).get("read_at");
        assertThat(secondReadAt).isEqualTo(firstReadAt);
    }

    @Test
    void 다른_회원의_리포트는_조회할_수_없다() throws Exception {
        Seed seed = seedCompletedCycle("sub-report-owner");
        String intruder = login("sub-report-intruder");

        mockMvc.perform(get("/api/reviews/reports/" + seed.reportId)
                        .header("Authorization", "Bearer " + intruder))
                .andExpect(status().isForbidden());
    }

    @Test
    void 리포트_목록은_회독_번호_역순이고_진행_중_회독은_제외된다() throws Exception {
        Seed seed = seedCompletedCycle("sub-report-list");
        seedSecondCycle(seed);
        folderReportRepository.save(FolderReport.start(seed.folderId, 3, Instant.parse("2026-10-20T00:00:00Z")));

        mockMvc.perform(get("/api/reviews/reports").param("folderId", seed.folderId)
                        .header("Authorization", "Bearer " + seed.token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.reports", hasSize(2)))
                .andExpect(jsonPath("$.reports[0].cycleNo").value(2))
                .andExpect(jsonPath("$.reports[1].cycleNo").value(1))
                .andExpect(jsonPath("$.reports[0].folderName").value("리포트폴더"))
                .andExpect(jsonPath("$.reports[0].totalCount").value(4))
                .andExpect(jsonPath("$.reports[0].correctCount").value(3));

        // folderId 없이 부르면 회원 전체 폴더의 리포트 목록
        mockMvc.perform(get("/api/reviews/reports")
                        .header("Authorization", "Bearer " + seed.token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.reports", hasSize(2)));
    }

    @Test
    void 상세_응답의_access는_FULL이다() throws Exception {
        Seed seed = seedCompletedCycle("sub-report-access");

        detail(seed.token, seed.reportId)
                .andExpect(jsonPath("$.access").value("FULL"));
    }

    // --- 시드 ---

    record Seed(String token, String folderId, String reportId, List<Quiz> quizzes) {
    }

    private Seed seedCompletedCycle(String subject) throws Exception {
        String token = login(subject);
        String memberId = subjectOf(token);

        QuizFolder folder = QuizFolder.create(memberId, "리포트폴더",
                List.of(new kr.moondeuk.api.review.quiz.domain.QuizFolderSource("file-1", SourceType.FILE)),
                List.of(quizCommand(1), quizCommand(2), quizCommand(3), quizCommand(4))).folder();
        quizFolderRepository.save(folder);
        List<Quiz> quizzes = folder.getQuizzes();

        Topic topicA = Topic.create(folder.getId(), "file-1", 0, "주제A", "원문A", KnowledgeType.FACT, Instant.now());
        Topic topicB = Topic.create(folder.getId(), "file-1", 1, "주제B", "원문B", KnowledgeType.FACT, Instant.now());
        topicRepository.saveAll(List.of(topicA, topicB));
        conceptRepository.saveAll(List.of(
                concept(topicA, quizzes.get(0), "개념A1", "정의A1"),
                concept(topicA, quizzes.get(1), "개념A2", "정의A2"),
                concept(topicB, quizzes.get(2), "개념B1", "정의B1"),
                concept(topicB, quizzes.get(3), "개념B2", "정의B2")));
        jdbcTemplate.update("UPDATE quiz SET topic_id = ? WHERE quiz_id IN (?, ?)",
                topicA.getId(), quizzes.get(0).getId(), quizzes.get(1).getId());
        jdbcTemplate.update("UPDATE quiz SET topic_id = ? WHERE quiz_id IN (?, ?)",
                topicB.getId(), quizzes.get(2).getId(), quizzes.get(3).getId());

        saveLog(quizzes.get(0).getId(), Grade.GOOD, Instant.parse("2026-10-06T01:00:00Z"), null);
        saveLog(quizzes.get(1).getId(), Grade.AGAIN, Instant.parse("2026-10-06T05:00:00Z"),
                wrongChoiceOf(quizzes.get(1)));
        saveLog(quizzes.get(2).getId(), Grade.GOOD, Instant.parse("2026-10-07T01:00:00Z"), null);
        saveLog(quizzes.get(3).getId(), Grade.GOOD, Instant.parse("2026-10-08T01:00:00Z"), null);

        FolderReport report = FolderReport.start(folder.getId(), 1, PERIOD_START).complete(COMPLETED_AT);
        folderReportRepository.save(report);
        return new Seed(token, folder.getId(), report.getId(), quizzes);
    }

    /** 2회독(기간 10-13~10-20): q1만 오답, 나머지 정답 → 4 중 3 정답, 주제A 1/2. */
    private String seedSecondCycle(Seed seed) {
        return seedSecondCycle(seed, COMPLETED_AT);
    }

    private String seedSecondCycle(Seed seed, Instant periodStart) {
        saveLog(seed.quizzes.get(0).getId(), Grade.AGAIN, Instant.parse("2026-10-15T01:00:00Z"),
                wrongChoiceOf(seed.quizzes.get(0)));
        saveLog(seed.quizzes.get(1).getId(), Grade.GOOD, Instant.parse("2026-10-15T02:00:00Z"), null);
        saveLog(seed.quizzes.get(2).getId(), Grade.GOOD, Instant.parse("2026-10-16T01:00:00Z"), null);
        saveLog(seed.quizzes.get(3).getId(), Grade.GOOD, Instant.parse("2026-10-16T02:00:00Z"), null);
        FolderReport second = FolderReport.start(seed.folderId, 2, periodStart)
                .complete(Instant.parse("2026-10-20T00:00:00Z"));
        folderReportRepository.save(second);
        return second.getId();
    }

    private QuizCommand quizCommand(int n) {
        return new QuizCommand("질문" + n, "정답" + n,
                List.of("정답" + n, "오답" + n + "-1", "오답" + n + "-2", "오답" + n + "-3"),
                "file-1", "소스", SourceType.FILE, null, null, "근거" + n, null);
    }

    private Concept concept(Topic topic, Quiz quiz, String name, String definition) {
        Concept concept = Concept.create(topic.getId(), name, definition, Instant.now());
        jdbcTemplate.update("UPDATE quiz SET concept_id = ? WHERE quiz_id = ?", concept.getId(), quiz.getId());
        return concept;
    }

    private void saveLog(String quizId, Grade grade, Instant reviewedAt, String selectedChoice) {
        reviewLogRepository.save(ReviewLog.reconstitute(UUID.randomUUID().toString(), quizId, grade,
                0, reviewedAt, selectedChoice, ReviewSource.APP));
    }

    private static String wrongChoiceOf(Quiz quiz) {
        return quiz.getChoices().stream()
                .filter(choice -> !choice.equals(quiz.getAnswer()))
                .findFirst().orElseThrow();
    }

    private ResultActions detail(String token, String reportId) throws Exception {
        return mockMvc.perform(get("/api/reviews/reports/" + reportId)
                .header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON));
    }
}
