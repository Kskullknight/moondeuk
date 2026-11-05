package kr.moondeuk.api.review.quiz.api;

import kr.moondeuk.api.review.quiz.domain.QuizCommand;
import kr.moondeuk.api.review.quiz.domain.QuizFolder;
import kr.moondeuk.api.review.quiz.domain.SourceType;
import kr.moondeuk.api.review.quiz.repository.QuizFolderRepository;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import kr.moondeuk.api.support.AbstractApiIntegrationTest;
import org.springframework.http.MediaType;

import java.time.Instant;
import java.util.List;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

// 퀴즈 폴더 수정·삭제 API 통합 테스트 — 폴더는 리포지토리로 직접 시드한다
class QuizFolderApiIntegrationTest extends AbstractApiIntegrationTest {

    @Autowired
    QuizFolderRepository folderRepository;

    @Autowired
    kr.moondeuk.api.review.reviewcard.application.ReviewCardService reviewCardService;

    @Nested
    class 폴더_목록_조회 {

        @Test
        void 내_폴더_목록을_퀴즈_수와_함께_반환한다() throws Exception {
            // given
            String accessToken = login("sub-folder-list");
            QuizFolder folder = seedFolder(subjectOf(accessToken));
            String strangerToken = login("sub-folder-listother");
            seedFolder(subjectOf(strangerToken));

            // when & then — 내 폴더 1개만, 퀴즈 2개
            mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                            .get("/api/quiz-folders")
                            .header("Authorization", "Bearer " + accessToken))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.folders.length()").value(1))
                    .andExpect(jsonPath("$.folders[0].folderId").value(folder.getId()))
                    .andExpect(jsonPath("$.folders[0].name").value("원래 이름"))
                    .andExpect(jsonPath("$.folders[0].active").value(true))
                    .andExpect(jsonPath("$.folders[0].quizCount").value(2))
                    .andExpect(jsonPath("$.folders[0].progress").value(0));
        }

        @Test
        void 생성_중인_폴더는_문항이_없어도_목록에_보이고_생성_중_표식과_잡_ID_를_싣는다() throws Exception {
            // given — 큐 경로(DEV-694)는 잡 시작 시 폴더를 먼저 만든다. 앱은 generating 으로 "만드는 중"을 그리고 잡을 이어서 폴링한다
            String accessToken = login("sub-folder-generating");
            QuizFolder done = seedFolder(subjectOf(accessToken));
            QuizFolder generating = QuizFolder.createEmpty(subjectOf(accessToken), "만드는 중", List.of(), "job-gen");
            folderRepository.save(generating);

            // when & then
            mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                            .get("/api/quiz-folders")
                            .header("Authorization", "Bearer " + accessToken))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.folders.length()").value(2))
                    .andExpect(jsonPath("$.folders[?(@.folderId == '" + generating.getId() + "')].generating").value(true))
                    .andExpect(jsonPath("$.folders[?(@.folderId == '" + generating.getId() + "')].generationJobId")
                            .value("job-gen"))
                    .andExpect(jsonPath("$.folders[?(@.folderId == '" + generating.getId() + "')].quizCount").value(0))
                    .andExpect(jsonPath("$.folders[?(@.folderId == '" + done.getId() + "')].generating").value(false));
        }

        @Test
        void 마지막_채점이_EASY인_퀴즈_비율이_진척도로_반환된다() throws Exception {
            // given — 시드 퀴즈 2개 중 1개에만 복습 카드를 붙여 EASY로 채점
            String accessToken = login("sub-folder-progress");
            QuizFolder folder = seedFolder(subjectOf(accessToken));
            String quizId = folder.getQuizzes().get(0).getId();
            reviewCardService.initializeCard(quizId, java.time.Instant.now());

            // when — 카드가 있는 퀴즈를 EASY로 채점
            mockMvc.perform(post("/api/reviews/cards/" + quizId + "/complete")
                            .header("Authorization", "Bearer " + accessToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"grade\": \"EASY\"}"))
                    .andExpect(status().isNoContent());

            // then — 퀴즈 2개 중 1개 EASY → 50%
            mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                            .get("/api/quiz-folders")
                            .header("Authorization", "Bearer " + accessToken))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.folders[0].quizCount").value(2))
                    .andExpect(jsonPath("$.folders[0].progress").value(50));
        }

        @Test
        void 단건_조회는_목록_항목과_동일한_요약을_반환한다() throws Exception {
            // given — 퀴즈 2개 중 1개 EASY 채점(진척도 50%)까지 재현해 값 동일성 검증(DEV-401)
            String accessToken = login("sub-folder-single");
            QuizFolder folder = seedFolder(subjectOf(accessToken));
            String quizId = folder.getQuizzes().get(0).getId();
            reviewCardService.initializeCard(quizId, java.time.Instant.now());
            mockMvc.perform(post("/api/reviews/cards/" + quizId + "/complete")
                            .header("Authorization", "Bearer " + accessToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"grade\": \"EASY\"}"))
                    .andExpect(status().isNoContent());

            // when & then — 목록 항목과 같은 스키마·값
            mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                            .get("/api/quiz-folders/" + folder.getId())
                            .header("Authorization", "Bearer " + accessToken))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.folderId").value(folder.getId()))
                    .andExpect(jsonPath("$.name").value("원래 이름"))
                    .andExpect(jsonPath("$.active").value(true))
                    .andExpect(jsonPath("$.quizCount").value(2))
                    .andExpect(jsonPath("$.progress").value(50))
                    .andExpect(jsonPath("$.example").value(false));
        }

        @Test
        void 단건_조회_남의_폴더는_403_없는_폴더는_404다() throws Exception {
            String accessToken = login("sub-folder-single403");
            QuizFolder folder = seedFolder(subjectOf(accessToken));
            String strangerToken = login("sub-folder-single-x");

            mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                            .get("/api/quiz-folders/" + folder.getId())
                            .header("Authorization", "Bearer " + strangerToken))
                    .andExpect(status().isForbidden());

            mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                            .get("/api/quiz-folders/nope")
                            .header("Authorization", "Bearer " + accessToken))
                    .andExpect(status().isNotFound());
        }

        @Test
        void 삭제한_폴더는_목록에서_빠진다() throws Exception {
            // given
            String accessToken = login("sub-folder-listdel");
            QuizFolder folder = seedFolder(subjectOf(accessToken));
            mockMvc.perform(delete("/api/quiz-folders/" + folder.getId())
                            .header("Authorization", "Bearer " + accessToken))
                    .andExpect(status().isNoContent());

            // when & then
            mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                            .get("/api/quiz-folders")
                            .header("Authorization", "Bearer " + accessToken))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.folders.length()").value(0));
        }
    }

    @Nested
    class 폴더_이름_수정 {

        @Test
        void 이름을_수정하면_200과_수정된_폴더를_반환한다() throws Exception {
            // given
            String accessToken = login("sub-folder-rename");
            QuizFolder folder = seedFolder(subjectOf(accessToken));

            // when & then
            mockMvc.perform(patch("/api/quiz-folders/" + folder.getId())
                            .header("Authorization", "Bearer " + accessToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"name\": \"새 이름\"}"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.folderId").value(folder.getId()))
                    .andExpect(jsonPath("$.name").value("새 이름"));

            // 재조회에도 반영 (퀴즈 목록 API의 폴더 이름)
            mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                            .get("/api/quiz-folders/" + folder.getId() + "/quizzes")
                            .header("Authorization", "Bearer " + accessToken))
                    .andExpect(jsonPath("$.name").value("새 이름"));
        }

        @Test
        void 빈_이름이면_400을_반환한다() throws Exception {
            // given
            String accessToken = login("sub-folder-blank");
            QuizFolder folder = seedFolder(subjectOf(accessToken));

            // when & then
            mockMvc.perform(patch("/api/quiz-folders/" + folder.getId())
                            .header("Authorization", "Bearer " + accessToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"name\": \"  \"}"))
                    .andExpect(status().isBadRequest());
        }

        @Test
        void 없는_폴더면_404를_반환한다() throws Exception {
            // given
            String accessToken = login("sub-folder-ghost");

            // when & then
            mockMvc.perform(patch("/api/quiz-folders/no-such-folder")
                            .header("Authorization", "Bearer " + accessToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"name\": \"이름\"}"))
                    .andExpect(status().isNotFound());
        }

        @Test
        void 타인의_폴더면_403을_반환한다() throws Exception {
            // given
            String ownerToken = login("sub-folder-owner");
            QuizFolder folder = seedFolder(subjectOf(ownerToken));
            String strangerToken = login("sub-folder-stranger");

            // when & then
            mockMvc.perform(patch("/api/quiz-folders/" + folder.getId())
                            .header("Authorization", "Bearer " + strangerToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"name\": \"이름\"}"))
                    .andExpect(status().isForbidden());
        }
    }

    @Nested
    class 폴더_활성_비활성 {

        @Test
        void 비활성화하면_200과_active_false를_반환한다() throws Exception {
            // given
            String accessToken = login("sub-folder-deactivate");
            QuizFolder folder = seedFolder(subjectOf(accessToken));

            // when & then
            mockMvc.perform(patch("/api/quiz-folders/" + folder.getId())
                            .header("Authorization", "Bearer " + accessToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"active\": false}"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.active").value(false));

            // 재조회 — 하위 퀴즈에도 전파
            mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                            .get("/api/quiz-folders/" + folder.getId() + "/quizzes")
                            .header("Authorization", "Bearer " + accessToken))
                    .andExpect(jsonPath("$.quizzes[0].active").value(false))
                    .andExpect(jsonPath("$.quizzes[1].active").value(false));
        }

        @Test
        void 다시_활성화하면_하위_퀴즈도_활성화된다() throws Exception {
            // given
            String accessToken = login("sub-folder-reactivate");
            QuizFolder folder = seedFolder(subjectOf(accessToken));
            mockMvc.perform(patch("/api/quiz-folders/" + folder.getId())
                            .header("Authorization", "Bearer " + accessToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"active\": false}"))
                    .andExpect(status().isOk());

            // when & then
            mockMvc.perform(patch("/api/quiz-folders/" + folder.getId())
                            .header("Authorization", "Bearer " + accessToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"active\": true}"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.active").value(true));

            mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                            .get("/api/quiz-folders/" + folder.getId() + "/quizzes")
                            .header("Authorization", "Bearer " + accessToken))
                    .andExpect(jsonPath("$.quizzes[0].active").value(true));
        }

        @Test
        void 빈_본문이면_400을_반환한다() throws Exception {
            // given
            String accessToken = login("sub-folder-emptybody");
            QuizFolder folder = seedFolder(subjectOf(accessToken));

            // when & then
            mockMvc.perform(patch("/api/quiz-folders/" + folder.getId())
                            .header("Authorization", "Bearer " + accessToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{}"))
                    .andExpect(status().isBadRequest());
        }
    }

    @Nested
    class 폴더_삭제 {

        @Test
        void 삭제하면_204를_반환하고_이후_조회는_404다() throws Exception {
            // given
            String accessToken = login("sub-folder-delete");
            QuizFolder folder = seedFolder(subjectOf(accessToken));

            // when
            mockMvc.perform(delete("/api/quiz-folders/" + folder.getId())
                            .header("Authorization", "Bearer " + accessToken))
                    .andExpect(status().isNoContent());

            // then - 폴더 하위 퀴즈 목록 조회도 404
            mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                            .get("/api/quiz-folders/" + folder.getId() + "/quizzes")
                            .header("Authorization", "Bearer " + accessToken))
                    .andExpect(status().isNotFound());
        }

        @Test
        void 없는_폴더면_404를_반환한다() throws Exception {
            // given
            String accessToken = login("sub-folder-delghost");

            // when & then
            mockMvc.perform(delete("/api/quiz-folders/no-such-folder")
                            .header("Authorization", "Bearer " + accessToken))
                    .andExpect(status().isNotFound());
        }

        @Test
        void 타인의_폴더면_403을_반환하고_삭제되지_않는다() throws Exception {
            // given
            String ownerToken = login("sub-folder-delowner");
            QuizFolder folder = seedFolder(subjectOf(ownerToken));
            String strangerToken = login("sub-folder-delstranger");

            // when
            mockMvc.perform(delete("/api/quiz-folders/" + folder.getId())
                            .header("Authorization", "Bearer " + strangerToken))
                    .andExpect(status().isForbidden());

            // then
            mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                            .get("/api/quiz-folders/" + folder.getId() + "/quizzes")
                            .header("Authorization", "Bearer " + ownerToken))
                    .andExpect(status().isOk());
        }
    }

    // --- 헬퍼 ---

    QuizFolder seedFolder(String memberId) {
        QuizFolder folder = QuizFolder.create(memberId, SourceType.FILE, "file-1",
                "원래 이름", List.of(
                        new QuizCommand("DDD란?", "도메인 주도 설계", java.util.List.of("도메인 주도 설계", "도메인 주도 설계-b2", "도메인 주도 설계-b3", "도메인 주도 설계-b4")),
                        new QuizCommand("TDD란?", "테스트 주도 개발", java.util.List.of("테스트 주도 개발", "테스트 주도 개발-b2", "테스트 주도 개발-b3", "테스트 주도 개발-b4")))).folder();
        return folderRepository.save(folder);
    }

}
