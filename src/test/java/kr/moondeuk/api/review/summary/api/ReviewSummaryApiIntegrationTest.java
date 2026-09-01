package kr.moondeuk.api.review.summary.api;

import kr.moondeuk.api.review.quiz.domain.QuizCommand;
import kr.moondeuk.api.review.quiz.domain.QuizFolder;
import kr.moondeuk.api.review.quiz.domain.SourceType;
import kr.moondeuk.api.review.quiz.repository.QuizFolderRepository;
import kr.moondeuk.api.review.reviewcard.application.ReviewCardService;
import kr.moondeuk.api.support.AbstractApiIntegrationTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;

import java.time.Instant;
import java.util.List;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

// 홈 요약(DEV-421) API 통합 테스트 — 카드 2장 중 1장을 채점하면 완료 1/전체 2, 스트릭 1
class ReviewSummaryApiIntegrationTest extends AbstractApiIntegrationTest {

    @Autowired
    QuizFolderRepository folderRepository;

    @Autowired
    ReviewCardService reviewCardService;

    @Test
    void 오늘_카운트와_주간_스트릭을_반환한다() throws Exception {
        // given — 오늘 due 카드 2장 중 1장을 채점
        String accessToken = login("sub-summary");
        QuizFolder folder = seedFolder(subjectOf(accessToken));
        String gradedId = folder.getQuizzes().get(0).getId();
        String pendingId = folder.getQuizzes().get(1).getId();
        Instant dueAt = Instant.now().minusSeconds(3600);
        reviewCardService.initializeCard(gradedId, dueAt);
        reviewCardService.initializeCard(pendingId, dueAt);

        mockMvc.perform(post("/api/reviews/cards/" + gradedId + "/complete")
                        .header("Authorization", "Bearer " + accessToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"grade\": \"GOOD\"}"))
                .andExpect(status().isNoContent());

        // when & then
        mockMvc.perform(get("/api/reviews/summary")
                        .header("Authorization", "Bearer " + accessToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.today.completed").value(1))
                .andExpect(jsonPath("$.today.total").value(2))
                .andExpect(jsonPath("$.week.length()").value(7))
                .andExpect(jsonPath("$.streakDays").value(1));
    }

    @Test
    void 기록이_없으면_모두_0이다() throws Exception {
        // given
        String accessToken = login("sub-summary-empty");

        // when & then
        mockMvc.perform(get("/api/reviews/summary")
                        .header("Authorization", "Bearer " + accessToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.today.completed").value(0))
                .andExpect(jsonPath("$.today.total").value(0))
                .andExpect(jsonPath("$.week.length()").value(7))
                .andExpect(jsonPath("$.streakDays").value(0));
    }

    QuizFolder seedFolder(String memberId) {
        QuizFolder folder = QuizFolder.create(memberId, SourceType.FILE, "file-1", "노트",
                List.of(new QuizCommand("질문1", "정답1", List.of("정답1", "오답1", "오답2", "오답3")),
                        new QuizCommand("질문2", "정답2", List.of("정답2", "오답1", "오답2", "오답3")))).folder();
        folderRepository.save(folder);
        return folder;
    }
}
