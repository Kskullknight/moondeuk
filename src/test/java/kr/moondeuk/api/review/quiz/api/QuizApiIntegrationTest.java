package kr.moondeuk.api.review.quiz.api;

import kr.moondeuk.api.review.quiz.domain.QuizCommand;
import kr.moondeuk.api.review.quiz.domain.QuizFolder;
import kr.moondeuk.api.review.quiz.domain.SourceType;
import kr.moondeuk.api.review.quiz.repository.QuizFolderRepository;
import kr.moondeuk.api.review.reviewcard.repository.ReviewCardRepository;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import kr.moondeuk.api.support.AbstractApiIntegrationTest;

import java.util.List;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.hasItem;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

// 퀴즈 CRUD API 통합 테스트 — 폴더는 리포지토리로 직접 시드한다 (노션 연동 불필요)
class QuizApiIntegrationTest extends AbstractApiIntegrationTest {

    @Autowired
    QuizFolderRepository folderRepository;

    @Autowired
    ReviewCardRepository cardRepository;

    @Nested
    class 퀴즈_목록_조회 {

        @Test
        void 폴더_정보와_퀴즈_목록을_반환한다() throws Exception {
            // given
            String accessToken = login("sub-quiz-list");
            QuizFolder folder = seedFolder(subjectOf(accessToken));

            // when & then
            mockMvc.perform(get("/api/quiz-folders/" + folder.getId() + "/quizzes")
                            .header("Authorization", "Bearer " + accessToken))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.folderId").value(folder.getId()))
                    .andExpect(jsonPath("$.name").value("스프링 노트"))
                    .andExpect(jsonPath("$.quizzes.length()").value(2))
                    .andExpect(jsonPath("$.quizzes[0].quizId").isNotEmpty())
                    // 목록 순서는 DB 구현에 의존하므로(운영 쿼리에 ORDER BY 없음) 순서 무관하게 검증한다
                    .andExpect(jsonPath("$.quizzes[*].question", containsInAnyOrder("DDD란?", "TDD란?")))
                    .andExpect(jsonPath("$.quizzes[*].answer", containsInAnyOrder("도메인 주도 설계", "테스트 주도 개발")))
                    .andExpect(jsonPath("$.quizzes[0].active").value(true));
        }

        @Test
        void 없는_폴더면_404를_반환한다() throws Exception {
            // given
            String accessToken = login("sub-quiz-nofolder");

            // when & then
            mockMvc.perform(get("/api/quiz-folders/no-such-folder/quizzes")
                            .header("Authorization", "Bearer " + accessToken))
                    .andExpect(status().isNotFound());
        }

        @Test
        void 타인의_폴더면_403을_반환한다() throws Exception {
            // given
            String ownerToken = login("sub-quiz-owner");
            QuizFolder folder = seedFolder(subjectOf(ownerToken));
            String strangerToken = login("sub-quiz-stranger");

            // when & then
            mockMvc.perform(get("/api/quiz-folders/" + folder.getId() + "/quizzes")
                            .header("Authorization", "Bearer " + strangerToken))
                    .andExpect(status().isForbidden());
        }

        @Test
        void 토큰이_없으면_401을_반환한다() throws Exception {
            mockMvc.perform(get("/api/quiz-folders/any/quizzes"))
                    .andExpect(status().isUnauthorized());
        }
    }

    @Nested
    class 퀴즈_수동_추가 {

        @Test
        void 보기_없는_수동_추가는_400을_반환한다() throws Exception {
            // given - 수동 추가 API는 아직 객관식 보기를 받지 않는다(outdated). 정책상 보기 없음은 오류.
            String accessToken = login("sub-quiz-add");
            QuizFolder folder = seedFolder(subjectOf(accessToken));

            // when & then
            mockMvc.perform(post("/api/quiz-folders/" + folder.getId() + "/quizzes")
                            .header("Authorization", "Bearer " + accessToken)
                            .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                            .content("{\"question\": \"OOP란?\", \"answer\": \"객체 지향 프로그래밍\"}"))
                    .andExpect(status().isBadRequest());
        }

        @Test
        void 빈_질문이면_400을_반환한다() throws Exception {
            // given
            String accessToken = login("sub-quiz-addblank");
            QuizFolder folder = seedFolder(subjectOf(accessToken));

            // when & then
            mockMvc.perform(post("/api/quiz-folders/" + folder.getId() + "/quizzes")
                            .header("Authorization", "Bearer " + accessToken)
                            .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                            .content("{\"question\": \"  \", \"answer\": \"정답\"}"))
                    .andExpect(status().isBadRequest());
        }

        @Test
        void 타인의_폴더면_403을_반환한다() throws Exception {
            // given
            String ownerToken = login("sub-quiz-addowner");
            QuizFolder folder = seedFolder(subjectOf(ownerToken));
            String strangerToken = login("sub-quiz-addstranger");

            // when & then
            mockMvc.perform(post("/api/quiz-folders/" + folder.getId() + "/quizzes")
                            .header("Authorization", "Bearer " + strangerToken)
                            .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                            .content("{\"question\": \"질문\", \"answer\": \"정답\"}"))
                    .andExpect(status().isForbidden());
        }
    }

    @Nested
    class 퀴즈_수정 {

        @Test
        void 질문만_수정하면_정답은_유지된다() throws Exception {
            // given
            String accessToken = login("sub-quiz-edit");
            QuizFolder folder = seedFolder(subjectOf(accessToken));
            String quizId = folder.getQuizzes().get(0).getId();

            // when & then
            mockMvc.perform(patch("/api/quiz-folders/" + folder.getId() + "/quizzes/" + quizId)
                            .header("Authorization", "Bearer " + accessToken)
                            .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                            .content("{\"question\": \"OOP란?\"}"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.quizId").value(quizId))
                    .andExpect(jsonPath("$.question").value("OOP란?"))
                    .andExpect(jsonPath("$.answer").value("도메인 주도 설계"));

            // 재조회에도 반영 (목록 순서는 DB 구현에 의존하므로 quizId로 특정해 검증)
            mockMvc.perform(get("/api/quiz-folders/" + folder.getId() + "/quizzes")
                            .header("Authorization", "Bearer " + accessToken))
                    .andExpect(jsonPath("$.quizzes[?(@.quizId == '" + quizId + "')].question", hasItem("OOP란?")));
        }

        @Test
        void 빈_본문이면_400을_반환한다() throws Exception {
            // given
            String accessToken = login("sub-quiz-editempty");
            QuizFolder folder = seedFolder(subjectOf(accessToken));
            String quizId = folder.getQuizzes().get(0).getId();

            // when & then
            mockMvc.perform(patch("/api/quiz-folders/" + folder.getId() + "/quizzes/" + quizId)
                            .header("Authorization", "Bearer " + accessToken)
                            .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                            .content("{}"))
                    .andExpect(status().isBadRequest());
        }

        @Test
        void 공백_질문이면_400을_반환한다() throws Exception {
            // given
            String accessToken = login("sub-quiz-editblank");
            QuizFolder folder = seedFolder(subjectOf(accessToken));
            String quizId = folder.getQuizzes().get(0).getId();

            // when & then
            mockMvc.perform(patch("/api/quiz-folders/" + folder.getId() + "/quizzes/" + quizId)
                            .header("Authorization", "Bearer " + accessToken)
                            .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                            .content("{\"question\": \"   \"}"))
                    .andExpect(status().isBadRequest());
        }

        @Test
        void 없는_퀴즈면_404를_반환한다() throws Exception {
            // given
            String accessToken = login("sub-quiz-editghost");
            QuizFolder folder = seedFolder(subjectOf(accessToken));

            // when & then
            mockMvc.perform(patch("/api/quiz-folders/" + folder.getId() + "/quizzes/no-such-quiz")
                            .header("Authorization", "Bearer " + accessToken)
                            .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                            .content("{\"question\": \"질문\"}"))
                    .andExpect(status().isNotFound());
        }
    }

    @Nested
    class 퀴즈_삭제 {

        @Test
        void 삭제하면_204를_반환하고_목록에서_사라진다() throws Exception {
            // given
            String accessToken = login("sub-quiz-delete");
            QuizFolder folder = seedFolder(subjectOf(accessToken));
            String quizId = folder.getQuizzes().get(0).getId();

            // when
            mockMvc.perform(delete("/api/quiz-folders/" + folder.getId() + "/quizzes/" + quizId)
                            .header("Authorization", "Bearer " + accessToken))
                    .andExpect(status().isNoContent());

            // then
            mockMvc.perform(get("/api/quiz-folders/" + folder.getId() + "/quizzes")
                            .header("Authorization", "Bearer " + accessToken))
                    .andExpect(jsonPath("$.quizzes.length()").value(1));
        }

        @Test
        void 없는_퀴즈면_404를_반환한다() throws Exception {
            // given
            String accessToken = login("sub-quiz-delghost");
            QuizFolder folder = seedFolder(subjectOf(accessToken));

            // when & then
            mockMvc.perform(delete("/api/quiz-folders/" + folder.getId() + "/quizzes/no-such-quiz")
                            .header("Authorization", "Bearer " + accessToken))
                    .andExpect(status().isNotFound());
        }

        @Test
        void 타인의_폴더면_403을_반환하고_삭제되지_않는다() throws Exception {
            // given
            String ownerToken = login("sub-quiz-delowner");
            QuizFolder folder = seedFolder(subjectOf(ownerToken));
            String quizId = folder.getQuizzes().get(0).getId();
            String strangerToken = login("sub-quiz-delstranger");

            // when
            mockMvc.perform(delete("/api/quiz-folders/" + folder.getId() + "/quizzes/" + quizId)
                            .header("Authorization", "Bearer " + strangerToken))
                    .andExpect(status().isForbidden());

            // then
            mockMvc.perform(get("/api/quiz-folders/" + folder.getId() + "/quizzes")
                            .header("Authorization", "Bearer " + ownerToken))
                    .andExpect(jsonPath("$.quizzes.length()").value(2));
        }
    }

    // --- 헬퍼 ---

    QuizFolder seedFolder(String memberId) {
        QuizFolder folder = QuizFolder.create(memberId, SourceType.NOTION, "notion-page-1",
                "스프링 노트", List.of(
                        new QuizCommand("DDD란?", "도메인 주도 설계", java.util.List.of("도메인 주도 설계", "도메인 주도 설계-b2", "도메인 주도 설계-b3", "도메인 주도 설계-b4")),
                        new QuizCommand("TDD란?", "테스트 주도 개발", java.util.List.of("테스트 주도 개발", "테스트 주도 개발-b2", "테스트 주도 개발-b3", "테스트 주도 개발-b4")))).folder();
        return folderRepository.save(folder);
    }

}
