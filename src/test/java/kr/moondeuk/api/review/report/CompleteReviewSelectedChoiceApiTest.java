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

// DEV-631: 채점 요청이 고른 보기(selectedChoice)와 푼 곳(source)을 review_log에 남긴다.
class CompleteReviewSelectedChoiceApiTest extends AbstractApiIntegrationTest {

    @Autowired
    QuizFolderRepository quizFolderRepository;

    @Autowired
    ReviewCardRepository reviewCardRepository;

    @Autowired
    JdbcTemplate jdbcTemplate;

    @Test
    void 채점_요청의_selectedChoice와_source가_review_log에_저장된다() throws Exception {
        String token = login("sub-choice-recorded");
        String quizId = seedDueCard(subjectOf(token));

        mockMvc.perform(post("/api/reviews/cards/" + quizId + "/complete")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"grade\":\"AGAIN\",\"selectedChoice\":\"오답보기2\",\"source\":\"LOCKSCREEN\"}"))
                .andExpect(status().isNoContent());

        Map<String, Object> row = jdbcTemplate.queryForMap(
                "SELECT selected_choice, source FROM review_log WHERE quiz_id = ?", quizId);
        assertThat(row.get("selected_choice")).isEqualTo("오답보기2");
        assertThat(row.get("source")).isEqualTo("LOCKSCREEN");
    }

    @Test
    void selectedChoice_없는_구버전_요청도_그대로_동작한다() throws Exception {
        String token = login("sub-choice-legacy");
        String quizId = seedDueCard(subjectOf(token));

        mockMvc.perform(post("/api/reviews/cards/" + quizId + "/complete")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"grade\":\"GOOD\"}"))
                .andExpect(status().isNoContent());

        Map<String, Object> row = jdbcTemplate.queryForMap(
                "SELECT selected_choice, source FROM review_log WHERE quiz_id = ?", quizId);
        assertThat(row.get("selected_choice")).isNull();
        assertThat(row.get("source")).isNull();
    }

    @Test
    void soft_delete된_퀴즈로_채점하면_409이고_review_log가_남지_않는다() throws Exception {
        String token = login("sub-choice-deleted-quiz");
        String quizId = seedDueCard(subjectOf(token));
        jdbcTemplate.update("UPDATE quiz SET is_deleted = 1 WHERE quiz_id = ?", quizId);
        Integer before = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM review_log WHERE quiz_id = ?", Integer.class, quizId);

        mockMvc.perform(post("/api/reviews/cards/" + quizId + "/attempt")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"grade\":\"GOOD\",\"source\":\"APP\"}"))
                .andExpect(status().isConflict());
        mockMvc.perform(post("/api/reviews/cards/" + quizId + "/complete")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"grade\":\"GOOD\",\"source\":\"APP\"}"))
                .andExpect(status().isConflict());

        Integer after = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM review_log WHERE quiz_id = ?", Integer.class, quizId);
        assertThat(after).isEqualTo(before);
    }

    private String seedDueCard(String memberId) {
        QuizFolder folder = QuizFolder.create(memberId, SourceType.FILE, "file-1", "폴더",
                List.of(new QuizCommand("q", "정답", List.of("정답", "오답보기2", "오답보기3", "오답보기4")))).folder();
        quizFolderRepository.save(folder);
        String quizId = folder.getQuizzes().get(0).getId();
        reviewCardRepository.save(ReviewCard.reconstitute(quizId, null, null,
                ReviewCardState.LEARNING, Instant.now().minus(1, ChronoUnit.DAYS), null));
        return quizId;
    }
}
