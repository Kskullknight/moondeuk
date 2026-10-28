package kr.moondeuk.api.review.report;

import java.time.Instant;
import java.time.temporal.ChronoUnit;

import kr.moondeuk.api.review.report.domain.FolderReport;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.ResultActions;

import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.nullValue;
import static org.hamcrest.Matchers.emptyOrNullString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 재생성 워크벤치 dev API — 폴더 상태 + 활성 퀴즈·개념 조회(GET /api/dev/workbench/regen/folders/{folderId}).
 * 워크벤치 탭이 개념별 오답 개수 표를 그리고 재생성 이력을 복원하는 데 쓴다.
 */
class RegenerationWorkbenchApiTest extends WeakRegenerationApiTestSupport {

    private ResultActions folder(String token, String folderId) throws Exception {
        return mockMvc.perform(get("/api/dev/workbench/regen/folders/" + folderId)
                .header("Authorization", "Bearer " + token));
    }

    @Test
    void 본인_폴더면_활성_퀴즈와_개념명을_돌려준다() throws Exception {
        Seed seed = seedRegenerableCycle("regen-wb-own");

        folder(seed.token(), seed.folderId())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.folder.folderId").value(seed.folderId()))
                .andExpect(jsonPath("$.folder.regeneratedAt").value(nullValue()))
                .andExpect(jsonPath("$.folder.activeRegenerationJobId").value(nullValue()))
                .andExpect(jsonPath("$.folder.inProgressCycle").value(nullValue()))
                .andExpect(jsonPath("$.quizzes", hasSize(countActiveQuizzes(seed.folderId()))))
                .andExpect(jsonPath("$.quizzes[0].conceptName").value(not(emptyOrNullString())))
                .andExpect(jsonPath("$.quizzes[0].topicTitle").value(not(emptyOrNullString())))
                .andExpect(jsonPath("$.quizzes[0].answer").value(not(emptyOrNullString())))
                .andExpect(jsonPath("$.quizzes[0].choices", hasSize(4)));
    }

    @Test
    void 타인_폴더면_403() throws Exception {
        Seed owner = seedRegenerableCycle("regen-wb-owner");
        String intruder = login("regen-wb-intruder");

        folder(intruder, owner.folderId()).andExpect(status().isForbidden());
    }

    @Test
    void 없는_폴더면_404() throws Exception {
        Seed seed = seedRegenerableCycle("regen-wb-missing");

        folder(seed.token(), "no-such-folder").andExpect(status().isNotFound());
    }

    @Test
    void 삭제된_퀴즈는_제외된다() throws Exception {
        Seed seed = seedRegenerableCycle("regen-wb-deleted");
        int before = countActiveQuizzes(seed.folderId());
        jdbcTemplate.update("UPDATE quiz SET is_deleted = 1 WHERE quiz_id = ?", seed.quizzes().get(0).getId());

        folder(seed.token(), seed.folderId())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.quizzes", hasSize(before - 1)));
    }

    @Test
    void 개념_없는_문항은_conceptName_null로_내려온다() throws Exception {
        Seed seed = seedRegenerableCycle("regen-wb-noconcept");
        String quizId = seed.quizzes().get(0).getId();
        jdbcTemplate.update("UPDATE quiz SET concept_id = NULL, topic_id = NULL WHERE quiz_id = ?", quizId);

        folder(seed.token(), seed.folderId())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.quizzes[?(@.quizId == '" + quizId + "')].conceptName", contains(nullValue())))
                .andExpect(jsonPath("$.quizzes[?(@.quizId == '" + quizId + "')].topicTitle", contains(nullValue())));
    }

    @Test
    void 문항은_주제_seq_청크_순서로_내려온다() throws Exception {
        Seed seed = seedRegenerableCycle("regen-wb-order");
        // 시드는 주제A(seq 0: q1·q2) → 주제B(seq 1: q3·q4). 주제A 를 뒤로 보내면 B 문항이 먼저 와야 한다
        jdbcTemplate.update("UPDATE topic SET seq = 9 WHERE folder_id = ? AND title = '주제A'", seed.folderId());

        folder(seed.token(), seed.folderId())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.quizzes[0].topicTitle").value("주제B"))
                .andExpect(jsonPath("$.quizzes[1].topicTitle").value("주제B"))
                .andExpect(jsonPath("$.quizzes[2].topicTitle").value("주제A"))
                .andExpect(jsonPath("$.quizzes[3].topicTitle").value("주제A"));
    }

    @Test
    void 재생성_시각과_진행중_회독을_반영한다() throws Exception {
        Seed seed = seedRegenerableCycle("regen-wb-state");
        Instant now = Instant.now().truncatedTo(ChronoUnit.SECONDS);
        quizFolderRepository.markRegenerated(seed.folderId(), now);
        folderReportRepository.save(FolderReport.start(seed.folderId(), 2, now, now));

        folder(seed.token(), seed.folderId())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.folder.regeneratedAt").value(not(nullValue())))
                .andExpect(jsonPath("$.folder.inProgressCycle.cycleNo").value(2))
                .andExpect(jsonPath("$.folder.inProgressCycle.periodStart").value(not(nullValue())));
    }
}
