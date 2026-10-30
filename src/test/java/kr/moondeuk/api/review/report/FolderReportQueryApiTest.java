package kr.moondeuk.api.review.report;

import kr.moondeuk.api.review.quiz.domain.Quiz;
import kr.moondeuk.api.review.report.domain.FolderReport;
import kr.moondeuk.api.review.reviewlog.domain.Grade;
import kr.moondeuk.api.review.reviewlog.domain.ReviewLog;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * DEV-631: 리포트 조회 — 저장된 payload 없이 열 때 기간 내 review_log·quiz·topic·concept를 집계한다.
 *
 * <p>시드는 {@link ReportApiTestSupport}.
 */
class FolderReportQueryApiTest extends ReportApiTestSupport {

    @Test
    void 리포트_상세_집계가_기간_내_정답_오답_기록과_일치한다() throws Exception {
        Seed seed = seedCompletedCycle("sub-report-agg");

        detail(seed.token(), seed.reportId())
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

        detail(seed.token(), seed.reportId())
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
        saveLog(seed.quizzes().get(2).getId(), Grade.AGAIN, Instant.parse("2026-10-09T01:00:00Z"),
                wrongChoiceOf(seed.quizzes().get(2)));

        detail(seed.token(), seed.reportId())
                .andExpect(jsonPath("$.correctCount").value(2))
                .andExpect(jsonPath("$.quizResults[?(@.correct == false)]", hasSize(2)));
    }

    @Test
    void 틀린_퀴즈_결과에_선지전문과_내가_고른_오답이_포함된다() throws Exception {
        Seed seed = seedCompletedCycle("sub-report-weak");
        Quiz wrong = seed.quizzes().get(1);

        // 전체 결과(주제 정답률 낮은 순→질문 순)에서 질문2가 오답 — [1]이 그 카드다
        detail(seed.token(), seed.reportId())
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
    void 퀴즈_결과에_근거_쪽수와_출처_파일_이름이_실린다() throws Exception {
        Seed seed = seedCompletedCycle("sub-report-evidence");
        // 저장값 세 경우(DEV-628): "3,4" = 3·4쪽, "" = 쪽 개념 없는 자료(md·txt), NULL = 쪽 정보 없는 퀴즈(도입 전)
        jdbcTemplate.update("UPDATE quiz SET evidence_pages = '3,4' WHERE quiz_id = ?", seed.quizzes().get(0).getId());
        jdbcTemplate.update("UPDATE quiz SET evidence_pages = '' WHERE quiz_id = ?", seed.quizzes().get(1).getId());

        // 주제A(질문1·2) → 주제B(질문3·4) 순
        detail(seed.token(), seed.reportId())
                .andExpect(jsonPath("$.quizResults[0].question").value("질문1"))
                .andExpect(jsonPath("$.quizResults[0].evidencePages").value(contains(3, 4)))
                .andExpect(jsonPath("$.quizResults[0].sourceName").value("소스"))
                .andExpect(jsonPath("$.quizResults[1].evidencePages").isArray())
                .andExpect(jsonPath("$.quizResults[1].evidencePages", hasSize(0)))
                .andExpect(jsonPath("$.quizResults[2].evidencePages").value(nullValue()))
                .andExpect(jsonPath("$.quizResults[2].sourceName").value("소스"));
    }

    @Test
    void 삭제_표시된_퀴즈도_집계에_포함된다() throws Exception {
        Seed seed = seedCompletedCycle("sub-report-deleted");
        jdbcTemplate.update("UPDATE quiz SET is_deleted = 1 WHERE quiz_id = ?",
                seed.quizzes().get(3).getId());

        detail(seed.token(), seed.reportId())
                .andExpect(jsonPath("$.totalCount").value(4))
                .andExpect(jsonPath("$.correctCount").value(3));
    }

    // 첫 회독은 폴더의 첫 회독 풀이부터라 "기간 전 풀이" 가 없다(DEV-659) — 경계는 2회독으로 검증한다.
    @Test
    void 기간_밖_풀이는_집계에서_제외된다() throws Exception {
        Seed seed = seedCompletedCycle("sub-report-window");
        // 2회독은 무료면 TEASER(DEV-671)라 습관·주제·문항이 빈다 — 집계 검증이 목적이라 프리미엄으로 전체를 본다
        giveSubscription(subjectOf(seed.token()), Instant.now().plus(Duration.ofDays(30)));
        String secondReportId = seedSecondCycle(seed);
        // 직전 완료 시각과 같은 초의 오답(직전 회독 몫), 완료 뒤 오답 — 2회독 집계에 영향 없어야 한다
        saveLog(seed.quizzes().get(1).getId(), Grade.AGAIN, COMPLETED_AT, wrongChoiceOf(seed.quizzes().get(1)));
        saveLog(seed.quizzes().get(1).getId(), Grade.AGAIN, Instant.parse("2026-10-21T00:00:00Z"),
                wrongChoiceOf(seed.quizzes().get(1)));

        detail(seed.token(), secondReportId)
                .andExpect(jsonPath("$.correctCount").value(3))
                .andExpect(jsonPath("$.quizResults[?(@.correct == false)]", hasSize(1)));
    }

    // 첫 회독은 하한 없이 폴더의 모든 회독 풀이를 본다 — 시작 경쟁으로 periodStart 보다 이른 행이 있어도 포함
    @Test
    void 첫_회독은_periodStart_이전_회독_풀이도_집계한다() throws Exception {
        Seed seed = seedCompletedCycle("sub-report-first-unbounded");
        // q1 의 유일한 풀이(10-06)를 periodStart(10-05) 앞으로 옮긴다 — 그래도 4문제 중 3정답이어야 한다
        jdbcTemplate.update("UPDATE review_log SET reviewed_at = ? WHERE quiz_id = ?",
                java.sql.Timestamp.valueOf("2026-10-04 00:00:00"), seed.quizzes().get(0).getId());

        detail(seed.token(), seed.reportId())
                .andExpect(jsonPath("$.totalCount").value(4))
                .andExpect(jsonPath("$.correctCount").value(3));
    }

    // 이후 회독도 집계 하한은 periodStart(그 회독의 첫 풀이)가 아니라 직전 완료 시각 — 첫 풀이 행이 exclusive 경계에 빠지지 않는다
    @Test
    void 이후_회독_집계는_periodStart가_아니라_직전_완료_시각부터다() throws Exception {
        Seed seed = seedCompletedCycle("sub-report-second-window");
        // 2회독은 무료면 TEASER(DEV-671)라 습관·주제·문항이 빈다 — 집계 검증이 목적이라 프리미엄으로 전체를 본다
        giveSubscription(subjectOf(seed.token()), Instant.now().plus(Duration.ofDays(30)));
        String secondReportId = seedSecondCycle(seed, Instant.parse("2026-10-15T01:00:00Z"));

        detail(seed.token(), secondReportId)
                .andExpect(jsonPath("$.totalCount").value(4))
                .andExpect(jsonPath("$.habit.periodDays").value(6));
    }

    @Test
    void 습관_지표는_풀이한_날짜를_중복_없이_센다() throws Exception {
        Seed seed = seedCompletedCycle("sub-report-habit");

        // 10-06(2건)·10-07·10-08 → 3일, 기간 KST 10-05~10-13 → 9일
        detail(seed.token(), seed.reportId())
                .andExpect(jsonPath("$.habit.solvedDays").value(3))
                .andExpect(jsonPath("$.habit.periodDays").value(9));
    }

    @Test
    void 습관_날짜별_풀이수는_기간_모든날짜를_KST로_채운다() throws Exception {
        Seed seed = seedCompletedCycle("sub-report-days-kst");
        // 10-07T16:00Z = KST 10-08 01:00 — UTC 날짜가 아니라 KST 날짜로 묶여야 한다
        saveLog(seed.quizzes().get(0).getId(), Grade.GOOD, Instant.parse("2026-10-07T16:00:00Z"), null);

        detail(seed.token(), seed.reportId())
                .andExpect(jsonPath("$.habit.days", hasSize(9)))
                .andExpect(jsonPath("$.habit.days[0].date").value("2026-10-05"))
                .andExpect(jsonPath("$.habit.days[8].date").value("2026-10-13"))
                .andExpect(jsonPath("$.habit.days[2].solvedCount").value(1))
                .andExpect(jsonPath("$.habit.days[3].solvedCount").value(2));
    }

    @Test
    void 습관_안푼날은_0으로_포함된다() throws Exception {
        Seed seed = seedCompletedCycle("sub-report-days-zero");

        detail(seed.token(), seed.reportId())
                .andExpect(jsonPath("$.habit.days[0].solvedCount").value(0))
                .andExpect(jsonPath("$.habit.days[4].solvedCount").value(0))
                .andExpect(jsonPath("$.habit.days[8].solvedCount").value(0));
    }

    @Test
    void 습관_같은날_여러번_풀면_풀이수에_모두_센다() throws Exception {
        Seed seed = seedCompletedCycle("sub-report-days-repeat");
        saveLog(seed.quizzes().get(0).getId(), Grade.AGAIN, Instant.parse("2026-10-06T03:00:00Z"),
                wrongChoiceOf(seed.quizzes().get(0)));

        // 10-06: q1·q2 + q1 재풀이 = 3
        detail(seed.token(), seed.reportId())
                .andExpect(jsonPath("$.habit.days[1].date").value("2026-10-06"))
                .andExpect(jsonPath("$.habit.days[1].solvedCount").value(3));
    }

    @Test
    void 습관_회독풀이_기록만_센다() throws Exception {
        Seed seed = seedCompletedCycle("sub-report-days-cycle-only");
        reviewLogRepository.save(ReviewLog.reconstitute(UUID.randomUUID().toString(),
                seed.quizzes().get(0).getId(), Grade.GOOD, 0, Instant.parse("2026-10-09T01:00:00Z"), null, null));

        detail(seed.token(), seed.reportId())
                .andExpect(jsonPath("$.habit.days[4].date").value("2026-10-09"))
                .andExpect(jsonPath("$.habit.days[4].solvedCount").value(0));
    }

    @Test
    void 첫_회독이면_이전_회독_수치가_null이다() throws Exception {
        Seed seed = seedCompletedCycle("sub-report-first");

        detail(seed.token(), seed.reportId())
                .andExpect(jsonPath("$.previous").value(nullValue()))
                .andExpect(jsonPath("$.topics[0].prevCorrectCount").value(nullValue()));
    }

    @Test
    void 두번째_회독이면_이전_회독_수치가_포함된다() throws Exception {
        Seed seed = seedCompletedCycle("sub-report-second");
        // 2회독은 무료면 TEASER(DEV-671)라 습관·주제·문항이 빈다 — 집계 검증이 목적이라 프리미엄으로 전체를 본다
        giveSubscription(subjectOf(seed.token()), Instant.now().plus(Duration.ofDays(30)));
        String secondReportId = seedSecondCycle(seed);

        detail(seed.token(), secondReportId)
                .andExpect(jsonPath("$.cycleNo").value(2))
                .andExpect(jsonPath("$.previous.cycleNo").value(1))
                .andExpect(jsonPath("$.previous.correctCount").value(3))
                .andExpect(jsonPath("$.previous.totalCount").value(4))
                .andExpect(jsonPath("$.topics[0].prevCorrectCount").value(1));
    }

    @Test
    void 리포트_열람_시_read_at이_갱신된다() throws Exception {
        Seed seed = seedCompletedCycle("sub-report-read");

        detail(seed.token(), seed.reportId()).andExpect(status().isOk());
        Object firstReadAt = jdbcTemplate.queryForMap(
                "SELECT read_at FROM folder_report WHERE report_id = ?", seed.reportId()).get("read_at");
        assertThat(firstReadAt).isNotNull();

        detail(seed.token(), seed.reportId()).andExpect(status().isOk());
        Object secondReadAt = jdbcTemplate.queryForMap(
                "SELECT read_at FROM folder_report WHERE report_id = ?", seed.reportId()).get("read_at");
        assertThat(secondReadAt).isEqualTo(firstReadAt);
    }

    @Test
    void 다른_회원의_리포트는_조회할_수_없다() throws Exception {
        Seed seed = seedCompletedCycle("sub-report-owner");
        String intruder = login("sub-report-intruder");

        mockMvc.perform(get("/api/reviews/reports/" + seed.reportId())
                        .header("Authorization", "Bearer " + intruder))
                .andExpect(status().isForbidden());
    }

    @Test
    void 리포트_목록은_회독_번호_역순이고_진행_중_회독은_제외된다() throws Exception {
        Seed seed = seedCompletedCycle("sub-report-list");
        seedSecondCycle(seed);
        folderReportRepository.save(FolderReport.start(seed.folderId(), 3, Instant.parse("2026-10-20T00:00:00Z")));

        mockMvc.perform(get("/api/reviews/reports").param("folderId", seed.folderId())
                        .header("Authorization", "Bearer " + seed.token()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.reports", hasSize(2)))
                .andExpect(jsonPath("$.reports[0].cycleNo").value(2))
                .andExpect(jsonPath("$.reports[1].cycleNo").value(1))
                .andExpect(jsonPath("$.reports[0].folderName").value("리포트폴더"))
                .andExpect(jsonPath("$.reports[0].totalCount").value(4))
                .andExpect(jsonPath("$.reports[0].correctCount").value(3));

        // folderId 없이 부르면 회원 전체 폴더의 리포트 목록
        mockMvc.perform(get("/api/reviews/reports")
                        .header("Authorization", "Bearer " + seed.token()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.reports", hasSize(2)));
    }

    @Test
    void 재생성_뒤_완료된_리포트의_목록_집계는_상세와_같고_옛_리포트는_그대로다() throws Exception {
        Seed seed = seedCompletedCycle("sub-report-list-regen");
        // 1회독 완료(10-13) 뒤 옛 세트 풀이(q1·q4, 10-14) → 재생성(10-16) → 새 세트 풀이(q2·q3, 10-17) → 2회독 완료(10-20)
        saveLog(seed.quizzes().get(0).getId(), Grade.GOOD, Instant.parse("2026-10-14T01:00:00Z"), null);
        saveLog(seed.quizzes().get(3).getId(), Grade.GOOD, Instant.parse("2026-10-14T02:00:00Z"), null);
        jdbcTemplate.update("UPDATE quiz_folder SET regenerated_at = ? WHERE folder_id = ?",
                java.sql.Timestamp.from(Instant.parse("2026-10-16T00:00:00Z")), seed.folderId());
        saveLog(seed.quizzes().get(1).getId(), Grade.GOOD, Instant.parse("2026-10-17T01:00:00Z"), null);
        saveLog(seed.quizzes().get(2).getId(), Grade.GOOD, Instant.parse("2026-10-17T02:00:00Z"), null);
        // 재생성 뒤 시작한 회독 — 트래커처럼 시작 때의 폴더 regenerated_at 을 스냅샷으로 남긴다
        FolderReport second = FolderReport.start(seed.folderId(), 2, Instant.parse("2026-10-17T01:00:00Z"),
                        Instant.parse("2026-10-16T00:00:00Z"))
                .complete(Instant.parse("2026-10-20T00:00:00Z"));
        folderReportRepository.save(second);

        detail(seed.token(), second.getId())
                .andExpect(jsonPath("$.totalCount").value(2))
                .andExpect(jsonPath("$.correctCount").value(2));
        mockMvc.perform(get("/api/reviews/reports").param("folderId", seed.folderId())
                        .header("Authorization", "Bearer " + seed.token()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.reports[0].cycleNo").value(2))
                .andExpect(jsonPath("$.reports[0].totalCount").value(2))
                .andExpect(jsonPath("$.reports[0].correctCount").value(2))
                .andExpect(jsonPath("$.reports[1].cycleNo").value(1))
                .andExpect(jsonPath("$.reports[1].totalCount").value(4))
                .andExpect(jsonPath("$.reports[1].correctCount").value(3));
    }

    @Test
    void 상세_응답의_access는_FULL이다() throws Exception {
        Seed seed = seedCompletedCycle("sub-report-access");

        detail(seed.token(), seed.reportId())
                .andExpect(jsonPath("$.access").value("FULL"));
    }
}
