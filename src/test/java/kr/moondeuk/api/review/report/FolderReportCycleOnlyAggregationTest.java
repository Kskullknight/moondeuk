package kr.moondeuk.api.review.report;

import kr.moondeuk.api.review.quiz.domain.QuizCommand;
import kr.moondeuk.api.review.quiz.domain.QuizFolder;
import kr.moondeuk.api.review.quiz.domain.SourceType;
import kr.moondeuk.api.review.quiz.repository.QuizFolderRepository;
import kr.moondeuk.api.review.reviewcard.domain.ReviewCard;
import kr.moondeuk.api.review.reviewcard.domain.ReviewCardState;
import kr.moondeuk.api.review.reviewcard.repository.ReviewCardRepository;
import kr.moondeuk.api.support.AbstractApiIntegrationTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.ResultActions;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

// DEV-649: 회독 완료 판정·리포트 정오는 **회독 풀이(attempt) 기록만** 본다.
// 구채점(complete, FSRS 시절 경로) 기록이 윈도에 섞여도 ① 조기 완료 ② 정오 뒤집힘
// ③ 다음 회독 누수가 일어나면 안 된다 — 2.0에서 FSRS는 없는 개념이다.
class FolderReportCycleOnlyAggregationTest extends AbstractApiIntegrationTest {

    @Autowired
    QuizFolderRepository quizFolderRepository;

    @Autowired
    ReviewCardRepository reviewCardRepository;

    @Autowired
    JdbcTemplate jdbcTemplate;

    @Test
    void 구채점_기록은_회독_완료를_진행시키지_않는다() throws Exception {
        String token = login("sub-cycle-only-complete");
        QuizFolder folder = seedFolder(subjectOf(token), 2);

        complete(token, folder.getQuizzes().get(0).getId(), "GOOD");
        complete(token, folder.getQuizzes().get(1).getId(), "GOOD");

        assertThat(completedReportCount(folder.getId())).isZero();
    }

    @Test
    void 리포트_정오는_회독풀이_기록만_본다() throws Exception {
        String token = login("sub-cycle-only-correct");
        QuizFolder folder = seedFolder(subjectOf(token), 3);
        String q0 = folder.getQuizzes().get(0).getId();
        String q1 = folder.getQuizzes().get(1).getId();
        String q2 = folder.getQuizzes().get(2).getId();

        attempt(token, q0, "GOOD");
        attempt(token, q1, "GOOD");
        complete(token, q0, "AGAIN");   // 구채점 오답이 회독 답을 덮으면 안 된다
        attempt(token, q2, "GOOD");

        mockMvc.perform(get("/api/reviews/reports/" + completedReportId(folder.getId()))
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalCount").value(3))
                .andExpect(jsonPath("$.correctCount").value(3));
    }

    @Test
    void 구채점이_섞여도_조기완료와_다음_회독_누수가_없다() throws Exception {
        String token = login("sub-cycle-only-stray");
        QuizFolder folder = seedFolder(subjectOf(token), 3);
        String q0 = folder.getQuizzes().get(0).getId();
        String q1 = folder.getQuizzes().get(1).getId();
        String q2 = folder.getQuizzes().get(2).getId();

        complete(token, q2, "AGAIN");   // 랩 밖 구채점 기록

        attempt(token, q0, "GOOD");
        attempt(token, q1, "GOOD");
        assertThat(completedReportCount(folder.getId())).isZero();   // 랩이 안 끝났으면 완료 없음

        attempt(token, q2, "GOOD");
        assertThat(completedReportCount(folder.getId())).isEqualTo(1);

        mockMvc.perform(get("/api/reviews/reports/" + completedReportId(folder.getId()))
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.correctCount").value(3));

        // 이어서 2회독 — 한 바퀴를 다 돌아야만 완료된다.
        // (reviewed_at 이 초 단위라 직전 회독과 같은 초의 풀이는 구분 불가 — 경계를 넘겨 진행)
        Thread.sleep(1100);
        attempt(token, q0, "GOOD");
        attempt(token, q1, "GOOD");
        assertThat(completedReportCount(folder.getId())).isEqualTo(1);
        attempt(token, q2, "GOOD");
        assertThat(completedReportCount(folder.getId())).isEqualTo(2);
    }

    private int completedReportCount(String folderId) {
        return jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM folder_report WHERE folder_id = ? AND completed_at IS NOT NULL",
                Integer.class, folderId);
    }

    private String completedReportId(String folderId) {
        return jdbcTemplate.queryForObject(
                "SELECT report_id FROM folder_report WHERE folder_id = ? AND completed_at IS NOT NULL "
                        + "ORDER BY cycle_no DESC LIMIT 1",
                String.class, folderId);
    }

    private QuizFolder seedFolder(String memberId, int quizCount) {
        List<QuizCommand> commands = new ArrayList<>();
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

    private ResultActions attempt(String token, String quizId, String grade) throws Exception {
        return mockMvc.perform(post("/api/reviews/cards/" + quizId + "/attempt")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"grade\":\"" + grade + "\",\"source\":\"APP\"}"))
                .andExpect(status().isNoContent());
    }

    private ResultActions complete(String token, String quizId, String grade) throws Exception {
        return mockMvc.perform(post("/api/reviews/cards/" + quizId + "/complete")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"grade\":\"" + grade + "\"}"))
                .andExpect(status().isNoContent());
    }
}
