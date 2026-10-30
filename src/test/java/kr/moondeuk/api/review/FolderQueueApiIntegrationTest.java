package kr.moondeuk.api.review;

import kr.moondeuk.api.review.quiz.domain.Quiz;
import kr.moondeuk.api.review.quiz.domain.QuizCommand;
import kr.moondeuk.api.review.quiz.domain.QuizFolder;
import kr.moondeuk.api.review.quiz.domain.SourceType;
import kr.moondeuk.api.review.quiz.repository.QuizFolderRepository;
import kr.moondeuk.api.support.AbstractApiIntegrationTest;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.Arrays;
import java.util.List;

import static org.hamcrest.Matchers.contains;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

// 폴더 큐(DEV-648) — GET /api/reviews/folders/{folderId}/queue.
// review_card 를 시드하지 않는다: 2.0 큐는 FSRS 카드 없이 폴더의 퀴즈만으로 만든다.
class FolderQueueApiIntegrationTest extends AbstractApiIntegrationTest {

    @Autowired
    QuizFolderRepository quizFolderRepository;

    @Nested
    class 조회 {

        @Test
        void 내_활성_폴더의_퀴즈를_id_오름차순으로_주고_삭제_퀴즈는_뺀다() throws Exception {
            // given — 퀴즈 3개 중 1개 소프트 삭제, 복습 카드 없음
            String token = login("sub-folder-queue");
            QuizFolder folder = seedFolder(subjectOf(token), "q0", "q1", "q2");
            String removed = folder.getQuizzes().get(1).getId();
            mockMvc.perform(delete("/api/quiz-folders/" + folder.getId() + "/quizzes/" + removed)
                            .header("Authorization", "Bearer " + token))
                    .andExpect(status().isNoContent());
            List<String> expected = folder.getQuizzes().stream().map(Quiz::getId)
                    .filter(id -> !id.equals(removed)).sorted().toList();

            // when & then
            mockMvc.perform(get("/api/reviews/folders/" + folder.getId() + "/queue")
                            .header("Authorization", "Bearer " + token))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.quizzes[*].quizId").value(contains(expected.toArray())));
        }

        @Test
        void 객관식_출제에_필요한_필드만_싣는다() throws Exception {
            // given
            String token = login("sub-folder-queue-fields");
            QuizFolder folder = seedFolder(subjectOf(token), "질문");
            Quiz quiz = folder.getQuizzes().get(0);

            // when & then — 보기는 저장 순서 그대로, due·정답 횟수는 없다
            mockMvc.perform(get("/api/reviews/folders/" + folder.getId() + "/queue")
                            .header("Authorization", "Bearer " + token))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.quizzes.length()").value(1))
                    .andExpect(jsonPath("$.quizzes[0].quizId").value(quiz.getId()))
                    .andExpect(jsonPath("$.quizzes[0].question").value("질문"))
                    .andExpect(jsonPath("$.quizzes[0].answer").value("a-질문"))
                    .andExpect(jsonPath("$.quizzes[0].choices").value(contains(quiz.getChoices().toArray())))
                    .andExpect(jsonPath("$.quizzes[0].example").value(false))
                    .andExpect(jsonPath("$.quizzes[0].sourceFileId").hasJsonPath())   // 회독 순환 큐 그룹핑 키 (DEV-649)
                    .andExpect(jsonPath("$.quizzes[0].sourceName").hasJsonPath())
                    .andExpect(jsonPath("$.quizzes[0].sourceType").hasJsonPath())
                    .andExpect(jsonPath("$.quizzes[0].dueAt").doesNotExist())
                    .andExpect(jsonPath("$.quizzes[0].gradedCount").doesNotExist());
        }

        @Test
        void 비활성_폴더면_빈_목록() throws Exception {
            // given
            String token = login("sub-folder-queue-inactive");
            QuizFolder folder = newFolder(subjectOf(token), "q0");
            folder.deactivate(); // 첫 저장 전에 — 저장된 폴더를 트랜잭션 밖에서 다시 저장하면 지연 로딩이 깨진다
            quizFolderRepository.save(folder);

            // when & then
            mockMvc.perform(get("/api/reviews/folders/" + folder.getId() + "/queue")
                            .header("Authorization", "Bearer " + token))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.quizzes.length()").value(0));
        }
    }

    @Nested
    class 접근_불가 {

        @Test
        void 없는_폴더면_404() throws Exception {
            // given
            String token = login("sub-folder-queue-ghost");

            // when & then
            mockMvc.perform(get("/api/reviews/folders/ghost-folder/queue")
                            .header("Authorization", "Bearer " + token))
                    .andExpect(status().isNotFound());
        }

        @Test
        void 삭제된_폴더면_404() throws Exception {
            // given
            String token = login("sub-folder-queue-deleted");
            QuizFolder folder = seedFolder(subjectOf(token), "q0");
            quizFolderRepository.delete(folder);

            // when & then
            mockMvc.perform(get("/api/reviews/folders/" + folder.getId() + "/queue")
                            .header("Authorization", "Bearer " + token))
                    .andExpect(status().isNotFound());
        }

        @Test
        void 남의_폴더면_403() throws Exception {
            // given
            String ownerToken = login("sub-folder-queue-owner");
            QuizFolder others = seedFolder(subjectOf(ownerToken), "q0");
            String token = login("sub-folder-queue-stranger");

            // when & then
            mockMvc.perform(get("/api/reviews/folders/" + others.getId() + "/queue")
                            .header("Authorization", "Bearer " + token))
                    .andExpect(status().isForbidden());
        }

        @Test
        void 인증_없이는_401() throws Exception {
            // when & then
            mockMvc.perform(get("/api/reviews/folders/any-folder/queue"))
                    .andExpect(status().isUnauthorized());
        }
    }

    private QuizFolder seedFolder(String memberId, String... questions) {
        QuizFolder folder = newFolder(memberId, questions);
        quizFolderRepository.save(folder);
        return folder;
    }

    private static QuizFolder newFolder(String memberId, String... questions) {
        List<QuizCommand> commands = Arrays.stream(questions)
                .map(q -> new QuizCommand(q, "a-" + q, List.of("a-" + q, "b-" + q, "c-" + q, "d-" + q)))
                .toList();
        return QuizFolder.create(memberId, SourceType.FILE, "file-1", "폴더", commands).folder();
    }
}
