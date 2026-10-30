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
 * DEV-671 후속: 리포트 열람 제한 — 무료 회원은 "무료로 1회 체험하기"로 고른 리포트 1개만 FULL, 그 밖은 TEASER.
 * TEASER 는 상단(폴더명·회독 번호·기간·정답률·지난 회독 대비)만 보내고 습관·주제·문항은 서버가 보내지 않는다.
 * 요금제는 조회할 때마다 판정한다 — 프리미엄 전환 시 지난 리포트도 열리고, 해지하면 다시 잠긴다(체험한 리포트는 계속 열림).
 */
class FolderReportAccessApiTest extends ReportApiTestSupport {

    @Test
    void 무료_체험_전에는_첫_리포트도_TEASER이고_체험할_수_있다() throws Exception {
        Seed seed = seedFreeCompletedCycle("sub-access-first");

        detail(seed.token(), seed.reportId())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.access").value("TEASER"))
                .andExpect(jsonPath("$.trialAvailable").value(true))
                .andExpect(jsonPath("$.totalCount").value(4))
                .andExpect(jsonPath("$.correctCount").value(3))
                .andExpect(jsonPath("$.habit").value(nullValue()))
                .andExpect(jsonPath("$.topics", hasSize(0)))
                .andExpect(jsonPath("$.quizResults", hasSize(0)));
    }

    @Test
    void TEASER는_정답률과_지난_회독_대비만_보낸다() throws Exception {
        Seed seed = seedFreeCompletedCycle("sub-access-second");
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
    void 무료_체험하면_그_리포트_전체를_돌려주고_이후에도_FULL이다() throws Exception {
        Seed seed = seedFreeCompletedCycle("sub-access-trial");
        String secondReportId = seedSecondCycle(seed);

        freeTrial(seed.token(), secondReportId)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.access").value("FULL"))
                .andExpect(jsonPath("$.trialAvailable").value(false))
                .andExpect(jsonPath("$.habit.solvedDays").exists())
                .andExpect(jsonPath("$.topics", hasSize(2)))
                .andExpect(jsonPath("$.quizResults", hasSize(4)));

        detail(seed.token(), secondReportId)
                .andExpect(jsonPath("$.access").value("FULL"))
                .andExpect(jsonPath("$.topics", hasSize(2)));
    }

    @Test
    void 체험을_쓰면_다른_리포트는_TEASER이고_더는_체험할_수_없다() throws Exception {
        Seed seed = seedFreeCompletedCycle("sub-access-trial-used");
        String secondReportId = seedSecondCycle(seed);
        freeTrial(seed.token(), secondReportId).andExpect(status().isOk());

        detail(seed.token(), seed.reportId())
                .andExpect(jsonPath("$.access").value("TEASER"))
                .andExpect(jsonPath("$.trialAvailable").value(false));
        freeTrial(seed.token(), seed.reportId())
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("REPORT_FREE_TRIAL_USED"));
    }

    @Test
    void 같은_리포트로_체험을_다시_부르면_그대로_FULL이다() throws Exception {
        Seed seed = seedFreeCompletedCycle("sub-access-trial-retry");

        freeTrial(seed.token(), seed.reportId()).andExpect(status().isOk());
        freeTrial(seed.token(), seed.reportId())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.access").value("FULL"));
    }

    @Test
    void 프리미엄은_체험을_기록하지_않는다() throws Exception {
        Seed seed = seedFreeCompletedCycle("sub-access-premium-trial");
        giveSubscription(subjectOf(seed.token()), Instant.now().plus(Duration.ofDays(30)));

        freeTrial(seed.token(), seed.reportId())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.access").value("FULL"));

        Integer rows = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM report_free_trial WHERE member_id = ?", Integer.class, subjectOf(seed.token()));
        assertThat(rows).isZero();
    }

    @Test
    void 남의_리포트는_체험할_수_없다() throws Exception {
        Seed owner = seedFreeCompletedCycle("sub-access-trial-owner");
        String other = login("sub-access-trial-other");

        freeTrial(other, owner.reportId()).andExpect(status().isForbidden());
        Integer rows = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM report_free_trial WHERE member_id = ?", Integer.class, subjectOf(other));
        assertThat(rows).isZero();
    }

    @Test
    void 진행_중_회독은_체험할_수_없다() throws Exception {
        Seed seed = seedFreeCompletedCycle("sub-access-trial-in-progress");
        jdbcTemplate.update("UPDATE folder_report SET completed_at = NULL WHERE report_id = ?", seed.reportId());

        freeTrial(seed.token(), seed.reportId()).andExpect(status().isNotFound());
    }

    @Test
    void 체험한_폴더를_지워도_체험은_돌아오지_않는다() throws Exception {
        Seed first = seedFreeCompletedCycle("sub-access-trial-deleted");
        Seed later = seedCompletedCycle(first.token(), "두번째폴더", Instant.parse("2026-10-20T00:00:00Z"));
        freeTrial(first.token(), first.reportId()).andExpect(status().isOk());
        jdbcTemplate.update("UPDATE quiz_folder SET is_deleted = 1 WHERE folder_id = ?", first.folderId());

        detail(first.token(), later.reportId())
                .andExpect(jsonPath("$.access").value("TEASER"))
                .andExpect(jsonPath("$.trialAvailable").value(false));
    }

    @Test
    void TEASER도_열람하면_read_at이_기록된다() throws Exception {
        Seed seed = seedFreeCompletedCycle("sub-access-teaser-read");

        detail(seed.token(), seed.reportId()).andExpect(jsonPath("$.access").value("TEASER"));

        Object readAt = jdbcTemplate.queryForMap(
                "SELECT read_at FROM folder_report WHERE report_id = ?", seed.reportId()).get("read_at");
        assertThat(readAt).isNotNull();
    }

    @Test
    void 프리미엄은_어느_리포트든_FULL이고_체험_표시가_없다() throws Exception {
        Seed seed = seedFreeCompletedCycle("sub-access-premium");
        giveSubscription(subjectOf(seed.token()), Instant.now().plus(Duration.ofDays(30)));
        String secondReportId = seedSecondCycle(seed);

        detail(seed.token(), secondReportId)
                .andExpect(jsonPath("$.access").value("FULL"))
                .andExpect(jsonPath("$.trialAvailable").value(false))
                .andExpect(jsonPath("$.topics", hasSize(2)))
                .andExpect(jsonPath("$.quizResults", hasSize(4)));
        detail(seed.token(), seed.reportId())
                .andExpect(jsonPath("$.access").value("FULL"));
    }

    @Test
    void 프리미엄으로_전환하면_무료일_때_받은_지난_리포트도_FULL이다() throws Exception {
        Seed seed = seedFreeCompletedCycle("sub-access-upgrade");
        String secondReportId = seedSecondCycle(seed);
        detail(seed.token(), secondReportId).andExpect(jsonPath("$.access").value("TEASER"));

        giveSubscription(subjectOf(seed.token()), Instant.now().plus(Duration.ofDays(30)));

        detail(seed.token(), secondReportId)
                .andExpect(jsonPath("$.access").value("FULL"))
                .andExpect(jsonPath("$.topics", hasSize(2)));
    }

    @Test
    void 프리미엄을_해지하면_체험한_리포트_외엔_TEASER다() throws Exception {
        Seed seed = seedFreeCompletedCycle("sub-access-downgrade");
        freeTrial(seed.token(), seed.reportId()).andExpect(status().isOk());
        giveSubscription(subjectOf(seed.token()), Instant.now().plus(Duration.ofDays(30)));
        String secondReportId = seedSecondCycle(seed);
        detail(seed.token(), secondReportId).andExpect(jsonPath("$.access").value("FULL"));

        giveSubscription(subjectOf(seed.token()), Instant.now().minus(Duration.ofDays(1)));

        detail(seed.token(), secondReportId)
                .andExpect(jsonPath("$.access").value("TEASER"))
                .andExpect(jsonPath("$.trialAvailable").value(false))
                .andExpect(jsonPath("$.habit").value(nullValue()))
                .andExpect(jsonPath("$.topics", hasSize(0)));
        detail(seed.token(), seed.reportId())
                .andExpect(jsonPath("$.access").value("FULL"));
    }
}
