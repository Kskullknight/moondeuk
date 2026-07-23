package kr.moondeuk.api.review.application;

import kr.moondeuk.api.review.domain.QuizCommand;
import kr.moondeuk.api.review.domain.QuizFolder;
import kr.moondeuk.api.review.domain.SourceType;
import kr.moondeuk.api.review.exception.QuizFolderAccessDeniedException;
import kr.moondeuk.api.review.exception.QuizFolderNotFoundException;
import kr.moondeuk.api.review.repository.QuizFolderRepository;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class QuizServiceTest {

    InMemoryQuizFolderRepository folderRepository = new InMemoryQuizFolderRepository();
    QuizService quizService = new QuizService(folderRepository);

    private QuizFolder savedFolder(String memberId) {
        QuizFolder folder = QuizFolder.create(memberId, SourceType.NOTION, "source-1", "노트",
                List.of(new QuizCommand("DDD란?", "도메인 주도 설계"),
                        new QuizCommand("TDD란?", "테스트 주도 개발"))).folder();
        return folderRepository.save(folder);
    }

    @Nested
    class 퀴즈_목록_조회 {

        @Test
        void 소유한_폴더의_퀴즈_목록을_반환한다() {
            // given
            QuizFolder folder = savedFolder("owner-1");

            // when
            QuizFolder found = quizService.getQuizzes("owner-1", folder.getId());

            // then
            assertThat(found.getId()).isEqualTo(folder.getId());
            assertThat(found.getQuizzes()).hasSize(2);
        }

        @Test
        void 없는_폴더면_QuizFolderNotFoundException을_던진다() {
            assertThatThrownBy(() -> quizService.getQuizzes("owner-1", "no-such-folder"))
                    .isInstanceOf(QuizFolderNotFoundException.class);
        }

        @Test
        void 타인의_폴더면_QuizFolderAccessDeniedException을_던진다() {
            // given
            QuizFolder folder = savedFolder("owner-1");

            // when & then
            assertThatThrownBy(() -> quizService.getQuizzes("stranger", folder.getId()))
                    .isInstanceOf(QuizFolderAccessDeniedException.class);
        }
    }

    @Nested
    class 퀴즈_수정 {

        @Test
        void 질문만_보내면_질문만_수정된다() {
            // given
            QuizFolder folder = savedFolder("owner-1");
            var target = folder.getQuizzes().get(0);

            // when
            var edited = quizService.editQuiz("owner-1", folder.getId(), target.getId(), "OOP란?", null);

            // then
            assertThat(edited.getQuestion()).isEqualTo("OOP란?");
            assertThat(edited.getAnswer()).isEqualTo("도메인 주도 설계");
        }

        @Test
        void 질문과_정답을_함께_수정한다() {
            // given
            QuizFolder folder = savedFolder("owner-1");
            var target = folder.getQuizzes().get(0);

            // when
            var edited = quizService.editQuiz("owner-1", folder.getId(), target.getId(),
                    "OOP란?", "객체 지향 프로그래밍");

            // then
            assertThat(edited.getQuestion()).isEqualTo("OOP란?");
            assertThat(edited.getAnswer()).isEqualTo("객체 지향 프로그래밍");
        }

        @Test
        void 둘_다_없으면_IllegalArgumentException을_던진다() {
            // given
            QuizFolder folder = savedFolder("owner-1");
            String quizId = folder.getQuizzes().get(0).getId();

            // when & then
            assertThatThrownBy(() -> quizService.editQuiz("owner-1", folder.getId(), quizId, null, null))
                    .isInstanceOf(IllegalArgumentException.class);
        }

        @Test
        void 없는_퀴즈면_QuizNotFoundException을_던진다() {
            // given
            QuizFolder folder = savedFolder("owner-1");

            // when & then
            assertThatThrownBy(() -> quizService.editQuiz("owner-1", folder.getId(),
                    "no-such-quiz", "질문", null))
                    .isInstanceOf(kr.moondeuk.api.review.exception.QuizNotFoundException.class);
        }

        @Test
        void 타인의_폴더면_QuizFolderAccessDeniedException을_던진다() {
            // given
            QuizFolder folder = savedFolder("owner-1");
            String quizId = folder.getQuizzes().get(0).getId();

            // when & then
            assertThatThrownBy(() -> quizService.editQuiz("stranger", folder.getId(), quizId, "질문", null))
                    .isInstanceOf(QuizFolderAccessDeniedException.class);
        }
    }

    @Nested
    class 퀴즈_삭제 {

        @Test
        void 퀴즈를_삭제하면_폴더에서_제거된다() {
            // given
            QuizFolder folder = savedFolder("owner-1");
            String quizId = folder.getQuizzes().get(0).getId();

            // when
            quizService.deleteQuiz("owner-1", folder.getId(), quizId);

            // then
            QuizFolder found = folderRepository.findById(folder.getId()).orElseThrow();
            assertThat(found.getQuiz(quizId)).isEmpty();
            assertThat(found.getQuizzes()).hasSize(1);
        }

        @Test
        void 없는_퀴즈면_QuizNotFoundException을_던진다() {
            // given
            QuizFolder folder = savedFolder("owner-1");

            // when & then
            assertThatThrownBy(() -> quizService.deleteQuiz("owner-1", folder.getId(), "no-such-quiz"))
                    .isInstanceOf(kr.moondeuk.api.review.exception.QuizNotFoundException.class);
        }

        @Test
        void 타인의_폴더면_QuizFolderAccessDeniedException을_던진다() {
            // given
            QuizFolder folder = savedFolder("owner-1");
            String quizId = folder.getQuizzes().get(0).getId();

            // when & then
            assertThatThrownBy(() -> quizService.deleteQuiz("stranger", folder.getId(), quizId))
                    .isInstanceOf(QuizFolderAccessDeniedException.class);
        }
    }

    static class InMemoryQuizFolderRepository implements QuizFolderRepository {

        final Map<String, QuizFolder> store = new HashMap<>();

        @Override
        public QuizFolder save(QuizFolder folder) {
            store.put(folder.getId(), folder);
            return folder;
        }

        @Override
        public Optional<QuizFolder> findById(String folderId) {
            return Optional.ofNullable(store.get(folderId));
        }

        @Override
        public void delete(QuizFolder folder) {
            store.remove(folder.getId());
        }
    }
}
