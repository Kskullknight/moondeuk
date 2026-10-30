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

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

// DEV-640: 회독 풀이(attempt) — 리포트 "같은 퀴즈로 한 번 더 풀기" 경로.
// FSRS를 건드리지 않고 review_log만 남기므로 due가 미래(이미 채점된 카드)여도 기록된다.
class ReviewCycleAttemptApiTest extends AbstractApiIntegrationTest {

    @Autowired
    QuizFolderRepository quizFolderRepository;

    @Autowired
    ReviewCardRepository reviewCardRepository;

    @Autowired
    JdbcTemplate jdbcTemplate;

    @Test
    void due가_미래인_카드도_회독_풀이로_기록된다() throws Exception {
        String token = login("sub-attempt-future");
        String quizId = seedCard(subjectOf(token), futureDue());

        attempt(token, quizId, "{\"grade\":\"AGAIN\",\"selectedChoice\":\"오답\",\"source\":\"APP\"}")
                .andExpect(status().isNoContent());

        Map<String, Object> row = jdbcTemplate.queryForMap(
                "SELECT grade, selected_choice, source FROM review_log WHERE quiz_id = ?", quizId);
        assertThat(row.get("grade")).isEqualTo("AGAIN");
        assertThat(row.get("selected_choice")).isEqualTo("오답");
        assertThat(row.get("source")).isEqualTo("APP");
    }

    @Test
    void 회독_풀이는_FSRS_상태를_바꾸지_않는다() throws Exception {
        String token = login("sub-attempt-fsrs");
        String quizId = seedCard(subjectOf(token), futureDue());

        attempt(token, quizId, "{\"grade\":\"GOOD\",\"source\":\"APP\"}")
                .andExpect(status().isNoContent());

        ReviewCard card = reviewCardRepository.findByQuizId(quizId).orElseThrow();
        assertThat(card.getDueAt()).isEqualTo(futureDue());
        assertThat(card.getState()).isEqualTo(ReviewCardState.LEARNING);
    }

    @Test
    void 회독_풀이도_회독_완료_판정을_일으킨다() throws Exception {
        String token = login("sub-attempt-cycle");
        QuizFolder folder = seedFolder(subjectOf(token), 2);

        for (var quiz : folder.getQuizzes()) {
            attempt(token, quiz.getId(), "{\"grade\":\"GOOD\",\"source\":\"APP\"}")
                    .andExpect(status().isNoContent());
        }

        Integer completed = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM folder_report WHERE folder_id = ? AND completed_at IS NOT NULL",
                Integer.class, folder.getId());
        assertThat(completed).isEqualTo(1);
    }

    @Test
    void 다른_회원의_퀴즈는_회독_풀이할_수_없다() throws Exception {
        String owner = login("sub-attempt-owner");
        String quizId = seedCard(subjectOf(owner), futureDue());
        String intruder = login("sub-attempt-intruder");

        attempt(intruder, quizId, "{\"grade\":\"GOOD\",\"source\":\"APP\"}")
                .andExpect(status().isForbidden());
    }

    private static Instant futureDue() {
        return Instant.parse("2030-01-01T00:00:00Z");
    }

    private String seedCard(String memberId, Instant dueAt) {
        QuizFolder folder = QuizFolder.create(memberId, SourceType.FILE, "file-1", "폴더",
                List.of(new QuizCommand("q", "정답", List.of("정답", "오답", "오답2", "오답3")))).folder();
        quizFolderRepository.save(folder);
        String quizId = folder.getQuizzes().get(0).getId();
        reviewCardRepository.save(ReviewCard.reconstitute(quizId, null, null,
                ReviewCardState.LEARNING, dueAt, null));
        return quizId;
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
                quiz.getId(), null, null, ReviewCardState.LEARNING, futureDue(), null)));
        return folder;
    }

    private org.springframework.test.web.servlet.ResultActions attempt(
            String token, String quizId, String body) throws Exception {
        return mockMvc.perform(post("/api/reviews/cards/" + quizId + "/attempt")
                .header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body));
    }
}
