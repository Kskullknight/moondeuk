package kr.moondeuk.api.review.quiz.api;

import kr.moondeuk.api.review.quiz.domain.QuizCommand;
import kr.moondeuk.api.review.quiz.domain.QuizFolder;
import kr.moondeuk.api.review.quiz.domain.SourceType;
import kr.moondeuk.api.review.quiz.repository.QuizFolderRepository;
import kr.moondeuk.api.review.reviewcard.domain.ReviewCard;
import kr.moondeuk.api.review.reviewcard.repository.ReviewCardRepository;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import kr.moondeuk.api.support.AbstractApiIntegrationTest;

import java.time.Instant;
import java.util.List;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;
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
        void 복습_카드가_없으면_복습_메타가_비어_있다() throws Exception {
            // given - 폴더만 시드하고 복습 카드는 만들지 않는다
            String accessToken = login("sub-quiz-nocard");
            QuizFolder folder = seedSingleQuizFolder(subjectOf(accessToken));

            // when & then
            mockMvc.perform(get("/api/quiz-folders/" + folder.getId() + "/quizzes")
                            .header("Authorization", "Bearer " + accessToken))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.quizzes[0].lastReviewedAt").doesNotExist())
                    .andExpect(jsonPath("$.quizzes[0].dueAt").doesNotExist());
        }

        @Test
        void 채점_전후로_복습_메타가_반영된다() throws Exception {
            // given - 카드는 생성 즉시 due, 채점 전이므로 lastReviewedAt은 비어 있다
            String accessToken = login("sub-quiz-meta");
            QuizFolder folder = seedSingleQuizFolder(subjectOf(accessToken));
            String quizId = folder.getQuizzes().get(0).getId();
            cardRepository.save(ReviewCard.createFor(quizId, Instant.parse("2026-07-25T09:00:00Z")));

            // when & then - 채점 전
            mockMvc.perform(get("/api/quiz-folders/" + folder.getId() + "/quizzes")
                            .header("Authorization", "Bearer " + accessToken))
                    .andExpect(jsonPath("$.quizzes[0].dueAt").value("2026-07-25T09:00:00Z"))
                    .andExpect(jsonPath("$.quizzes[0].lastReviewedAt").doesNotExist());

            // when - 채점
            mockMvc.perform(post("/api/reviews/cards/" + quizId + "/complete")
                            .header("Authorization", "Bearer " + accessToken)
                            .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                            .content("{\"grade\": \"GOOD\"}"))
                    .andExpect(status().isNoContent());

            // then - 채점 시각이 기록되고 다음 예정일이 미뤄진다
            mockMvc.perform(get("/api/quiz-folders/" + folder.getId() + "/quizzes")
                            .header("Authorization", "Bearer " + accessToken))
                    .andExpect(jsonPath("$.quizzes[0].lastReviewedAt").exists())
                    .andExpect(jsonPath("$.quizzes[0].dueAt").value(not("2026-07-25T09:00:00Z")));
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
    class 퀴즈_단건_조회 {

        @Test
        void 퀴즈_한_건을_복습_메타와_함께_반환한다() throws Exception {
            // given
            String accessToken = login("sub-quiz-one");
            QuizFolder folder = seedSingleQuizFolder(subjectOf(accessToken));
            String quizId = folder.getQuizzes().get(0).getId();
            cardRepository.save(ReviewCard.createFor(quizId, Instant.parse("2026-07-25T09:00:00Z")));

            // when & then
            mockMvc.perform(get("/api/quiz-folders/" + folder.getId() + "/quizzes/" + quizId)
                            .header("Authorization", "Bearer " + accessToken))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.quizId").value(quizId))
                    .andExpect(jsonPath("$.question").value("DDD란?"))
                    .andExpect(jsonPath("$.answer").value("도메인 주도 설계"))
                    .andExpect(jsonPath("$.choices.length()").value(4))
                    .andExpect(jsonPath("$.active").value(true))
                    .andExpect(jsonPath("$.dueAt").value("2026-07-25T09:00:00Z"))
                    .andExpect(jsonPath("$.lastReviewedAt").doesNotExist());
        }

        @Test
        void 없는_퀴즈면_404를_반환한다() throws Exception {
            // given
            String accessToken = login("sub-quiz-oneghost");
            QuizFolder folder = seedFolder(subjectOf(accessToken));

            // when & then
            mockMvc.perform(get("/api/quiz-folders/" + folder.getId() + "/quizzes/no-such-quiz")
                            .header("Authorization", "Bearer " + accessToken))
                    .andExpect(status().isNotFound());
        }

        @Test
        void 삭제된_퀴즈면_404를_반환한다() throws Exception {
            // given
            String accessToken = login("sub-quiz-onedeleted");
            QuizFolder folder = seedFolder(subjectOf(accessToken));
            String quizId = folder.getQuizzes().get(0).getId();
            mockMvc.perform(delete("/api/quiz-folders/" + folder.getId() + "/quizzes/" + quizId)
                            .header("Authorization", "Bearer " + accessToken))
                    .andExpect(status().isNoContent());

            // when & then
            mockMvc.perform(get("/api/quiz-folders/" + folder.getId() + "/quizzes/" + quizId)
                            .header("Authorization", "Bearer " + accessToken))
                    .andExpect(status().isNotFound());
        }

        @Test
        void 없는_폴더면_404를_반환한다() throws Exception {
            // given
            String accessToken = login("sub-quiz-onenofolder");

            // when & then
            mockMvc.perform(get("/api/quiz-folders/no-such-folder/quizzes/any-quiz")
                            .header("Authorization", "Bearer " + accessToken))
                    .andExpect(status().isNotFound());
        }

        @Test
        void 타인의_폴더면_403을_반환한다() throws Exception {
            // given
            String ownerToken = login("sub-quiz-oneowner");
            QuizFolder folder = seedFolder(subjectOf(ownerToken));
            String quizId = folder.getQuizzes().get(0).getId();
            String strangerToken = login("sub-quiz-onestranger");

            // when & then
            mockMvc.perform(get("/api/quiz-folders/" + folder.getId() + "/quizzes/" + quizId)
                            .header("Authorization", "Bearer " + strangerToken))
                    .andExpect(status().isForbidden());
        }

        @Test
        void 토큰이_없으면_401을_반환한다() throws Exception {
            mockMvc.perform(get("/api/quiz-folders/any/quizzes/any-quiz"))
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
            cardRepository.save(ReviewCard.createFor(quizId, Instant.parse("2026-07-25T09:00:00Z")));

            // when & then - 수정 응답도 복습 메타를 그대로 싣는다
            mockMvc.perform(patch("/api/quiz-folders/" + folder.getId() + "/quizzes/" + quizId)
                            .header("Authorization", "Bearer " + accessToken)
                            .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                            .content("{\"question\": \"OOP란?\"}"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.quizId").value(quizId))
                    .andExpect(jsonPath("$.question").value("OOP란?"))
                    .andExpect(jsonPath("$.answer").value("도메인 주도 설계"))
                    .andExpect(jsonPath("$.dueAt").value("2026-07-25T09:00:00Z"));

            // 재조회에도 반영 (목록 순서는 DB 구현에 의존하므로 quizId로 특정해 검증)
            mockMvc.perform(get("/api/quiz-folders/" + folder.getId() + "/quizzes")
                            .header("Authorization", "Bearer " + accessToken))
                    .andExpect(jsonPath("$.quizzes[?(@.quizId == '" + quizId + "')].question", hasItem("OOP란?")));
        }

        @Test
        void 보기에_없는_새_정답으로_수정하면_정답_보기_내용이_교체된다() throws Exception {
            // given
            String accessToken = login("sub-quiz-editanswer");
            QuizFolder folder = seedSingleQuizFolder(subjectOf(accessToken));
            String quizId = folder.getQuizzes().get(0).getId();

            // when & then — 앱의 정답 자유 편집(DEV-340): 정답 보기의 텍스트만 바뀐다
            mockMvc.perform(patch("/api/quiz-folders/" + folder.getId() + "/quizzes/" + quizId)
                            .header("Authorization", "Bearer " + accessToken)
                            .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                            .content("{\"answer\": \"도메인 주도 개발론\"}"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.answer").value("도메인 주도 개발론"))
                    .andExpect(jsonPath("$.choices.length()").value(4))
                    .andExpect(jsonPath("$.choices", hasItem("도메인 주도 개발론")))
                    .andExpect(jsonPath("$.choices", not(hasItem("도메인 주도 설계"))));

            // 재조회에도 영속 반영 — quiz_choices 행이 실제로 바뀌었는지 확인
            mockMvc.perform(get("/api/quiz-folders/" + folder.getId() + "/quizzes/" + quizId)
                            .header("Authorization", "Bearer " + accessToken))
                    .andExpect(jsonPath("$.answer").value("도메인 주도 개발론"))
                    .andExpect(jsonPath("$.choices", hasItem("도메인 주도 개발론")))
                    .andExpect(jsonPath("$.choices", not(hasItem("도메인 주도 설계"))));
        }

        @Test
        void 기존_다른_보기_텍스트로_수정하면_정답이_재지정된다() throws Exception {
            // given
            String accessToken = login("sub-quiz-repoint");
            QuizFolder folder = seedSingleQuizFolder(subjectOf(accessToken));
            String quizId = folder.getQuizzes().get(0).getId();

            // when & then — 보기 목록은 그대로, 정답만 다른 보기로
            mockMvc.perform(patch("/api/quiz-folders/" + folder.getId() + "/quizzes/" + quizId)
                            .header("Authorization", "Bearer " + accessToken)
                            .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                            .content("{\"answer\": \"도메인 주도 설계-b2\"}"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.answer").value("도메인 주도 설계-b2"))
                    .andExpect(jsonPath("$.choices.length()").value(4))
                    .andExpect(jsonPath("$.choices", hasItem("도메인 주도 설계")));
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

    // 퀴즈가 하나뿐인 폴더 — quizzes[0]으로 특정 퀴즈를 단언해야 하는 테스트용(목록 순서는 DB 구현에 의존한다)
    QuizFolder seedSingleQuizFolder(String memberId) {
        QuizFolder folder = QuizFolder.create(memberId, SourceType.NOTION, "notion-page-1",
                "스프링 노트", List.of(
                        new QuizCommand("DDD란?", "도메인 주도 설계", java.util.List.of("도메인 주도 설계", "도메인 주도 설계-b2", "도메인 주도 설계-b3", "도메인 주도 설계-b4")))).folder();
        return folderRepository.save(folder);
    }

}
