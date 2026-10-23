package kr.moondeuk.api.review.report;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * DEV-671: 리포트 열람 제한 — 무료 회원은 계정에서 가장 먼저 완주한 리포트만 FULL, 그 뒤는 TEASER.
 * TEASER 는 상단(폴더명·회독 번호·기간·정답률·지난 회독 대비)만 보내고 습관·주제·문항은 서버가 보내지 않는다.
 * 요금제는 조회할 때마다 판정한다 — 프리미엄 전환 시 지난 리포트도 열리고, 해지하면 다시 잠긴다.
 */
class FolderReportAccessApiTest extends ReportApiTestSupport {

    @Test
    void 무료_첫_리포트는_FULL이다() throws Exception {
        Seed seed = seedCompletedCycle("sub-access-first");

        detail(seed.token(), seed.reportId())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.access").value("FULL"))
                .andExpect(jsonPath("$.totalCount").value(4))
                .andExpect(jsonPath("$.correctCount").value(3))
                .andExpect(jsonPath("$.habit.periodDays").value(9))
                .andExpect(jsonPath("$.topics", hasSize(2)))
                .andExpect(jsonPath("$.quizResults", hasSize(4)));
    }

    @Test
    void 무료_두번째_리포트는_TEASER로_정답률과_지난_회독_대비만_보낸다() throws Exception {
        Seed seed = seedCompletedCycle("sub-access-second");
        String secondReportId = seedSecondCycle(seed);

        detail(seed.token(), secondReportId)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.access").value("TEASER"))
                .andExpect(jsonPath("$.reportId").value(secondReportId))
                .andExpect(jsonPath("$.folderName").value("리포트폴더"))
                .andExpect(jsonPath("$.cycleNo").value(2))
                .andExpect(jsonPath("$.periodStart").value("2026-10-13T00:00:00Z"))
                .andExpect(jsonPath("$.completedAt").value("2026-10-20T00:00:00Z"))
                .andExpect(jsonPath("$.totalCount").value(4))
                .andExpect(jsonPath("$.correctCount").value(3))
                .andExpect(jsonPath("$.previous.cycleNo").value(1))
                .andExpect(jsonPath("$.previous.totalCount").value(4))
                .andExpect(jsonPath("$.previous.correctCount").value(3))
                .andExpect(jsonPath("$.habit").value(nullValue()))
                .andExpect(jsonPath("$.topics", hasSize(0)))
                .andExpect(jsonPath("$.quizResults", hasSize(0)));
    }

    @Test
    void TEASER도_열람하면_read_at이_기록된다() throws Exception {
        Seed seed = seedCompletedCycle("sub-access-teaser-read");
        String secondReportId = seedSecondCycle(seed);

        detail(seed.token(), secondReportId).andExpect(jsonPath("$.access").value("TEASER"));

        Object readAt = jdbcTemplate.queryForMap(
                "SELECT read_at FROM folder_report WHERE report_id = ?", secondReportId).get("read_at");
        assertThat(readAt).isNotNull();
    }

    @Test
    void 다른_폴더의_나중_리포트도_TEASER다() throws Exception {
        Seed first = seedCompletedCycle("sub-access-other-folder");
        Seed later = seedCompletedCycle(first.token(), "두번째폴더", Instant.parse("2026-10-20T00:00:00Z"));

        detail(first.token(), later.reportId())
                .andExpect(jsonPath("$.access").value("TEASER"))
                .andExpect(jsonPath("$.folderName").value("두번째폴더"));
        detail(first.token(), first.reportId())
                .andExpect(jsonPath("$.access").value("FULL"));
    }

    @Test
    void 첫_리포트는_폴더_생성순이_아니라_가장_먼저_완주한_리포트다() throws Exception {
        Seed createdFirst = seedCompletedCycle("sub-access-completed-order");
        Seed completedFirst = seedCompletedCycle(createdFirst.token(), "먼저완주",
                Instant.parse("2026-10-12T00:00:00Z"));

        detail(createdFirst.token(), completedFirst.reportId())
                .andExpect(jsonPath("$.access").value("FULL"));
        detail(createdFirst.token(), createdFirst.reportId())
                .andExpect(jsonPath("$.access").value("TEASER"));
    }

    @Test
    void 프리미엄은_어느_리포트든_FULL이다() throws Exception {
        Seed seed = seedCompletedCycle("sub-access-premium");
        giveSubscription(subjectOf(seed.token()), Instant.now().plus(Duration.ofDays(30)));
        String secondReportId = seedSecondCycle(seed);

        detail(seed.token(), secondReportId)
                .andExpect(jsonPath("$.access").value("FULL"))
                .andExpect(jsonPath("$.totalCount").value(4))
                .andExpect(jsonPath("$.previous.cycleNo").value(1))
                .andExpect(jsonPath("$.topics", hasSize(2)))
                .andExpect(jsonPath("$.quizResults", hasSize(4)));
        detail(seed.token(), seed.reportId())
                .andExpect(jsonPath("$.access").value("FULL"));
    }

    @Test
    void 프리미엄으로_전환하면_무료일_때_받은_지난_리포트도_FULL이다() throws Exception {
        Seed seed = seedCompletedCycle("sub-access-upgrade");
        String secondReportId = seedSecondCycle(seed);
        detail(seed.token(), secondReportId).andExpect(jsonPath("$.access").value("TEASER"));

        giveSubscription(subjectOf(seed.token()), Instant.now().plus(Duration.ofDays(30)));

        detail(seed.token(), secondReportId)
                .andExpect(jsonPath("$.access").value("FULL"))
                .andExpect(jsonPath("$.topics", hasSize(2)));
    }

    @Test
    void 프리미엄을_해지하면_프리미엄일_때_받은_리포트도_첫_리포트_외엔_TEASER다() throws Exception {
        Seed seed = seedCompletedCycle("sub-access-downgrade");
        giveSubscription(subjectOf(seed.token()), Instant.now().plus(Duration.ofDays(30)));
        String secondReportId = seedSecondCycle(seed);
        detail(seed.token(), secondReportId).andExpect(jsonPath("$.access").value("FULL"));

        giveSubscription(subjectOf(seed.token()), Instant.now().minus(Duration.ofDays(1)));

        detail(seed.token(), secondReportId)
                .andExpect(jsonPath("$.access").value("TEASER"))
                .andExpect(jsonPath("$.habit").value(nullValue()))
                .andExpect(jsonPath("$.topics", hasSize(0)));
        detail(seed.token(), seed.reportId())
                .andExpect(jsonPath("$.access").value("FULL"));
    }

    @Test
    void 삭제된_폴더의_더_이른_리포트가_첫_리포트다() throws Exception {
        Seed first = seedCompletedCycle("sub-access-deleted-first");
        Seed later = seedCompletedCycle(first.token(), "두번째폴더", Instant.parse("2026-10-20T00:00:00Z"));
        jdbcTemplate.update("UPDATE quiz_folder SET is_deleted = 1 WHERE folder_id = ?", first.folderId());

        detail(first.token(), later.reportId())
                .andExpect(jsonPath("$.access").value("TEASER"));
    }

    @Test
    void 진행_중_회독은_첫_리포트_판정에_들지_않는다() throws Exception {
        String token = login("sub-access-in-progress");
        Seed inProgress = seedCompletedCycle(token, "진행중폴더", Instant.parse("2026-10-01T00:00:00Z"));
        jdbcTemplate.update("UPDATE folder_report SET completed_at = NULL WHERE report_id = ?",
                inProgress.reportId());
        Seed completed = seedCompletedCycle(token, "완주폴더", COMPLETED_AT);

        detail(token, completed.reportId())
                .andExpect(jsonPath("$.access").value("FULL"));
    }
}
