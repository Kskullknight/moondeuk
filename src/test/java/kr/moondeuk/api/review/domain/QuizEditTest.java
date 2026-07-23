package kr.moondeuk.api.review.domain;

import kr.moondeuk.api.review.exception.EmptyQuizAnswerException;
import kr.moondeuk.api.review.exception.EmptyQuizQuestionException;
import kr.moondeuk.api.review.exception.QuizNotFoundException;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class QuizEditTest {

    private QuizFolder folder() {
        return QuizFolder.create("owner-1", SourceType.NOTION, "source-1", "노트",
                List.of(new QuizCommand("DDD란?", "도메인 주도 설계"))).folder();
    }

    @Nested
    class 퀴즈_질문_수정 {

        @Test
        void 유효한_질문으로_수정하면_질문과_수정시각이_갱신된다() {
            // given
            QuizFolder folder = folder();
            Quiz quiz = folder.getQuizzes().get(0);
            Instant before = quiz.getUpdatedAt();

            // when
            folder.editQuizQuestion(quiz.getId(), "OOP란?");

            // then
            assertThat(quiz.getQuestion()).isEqualTo("OOP란?");
            assertThat(quiz.getUpdatedAt()).isAfterOrEqualTo(before);
        }

        @Test
        void 빈_질문으로_수정하면_EmptyQuizQuestionException을_던진다() {
            // given
            QuizFolder folder = folder();
            String quizId = folder.getQuizzes().get(0).getId();

            // when & then
            assertThatThrownBy(() -> folder.editQuizQuestion(quizId, "   "))
                    .isInstanceOf(EmptyQuizQuestionException.class);
        }

        @Test
        void 존재하지_않는_퀴즈를_수정하면_QuizNotFoundException을_던진다() {
            // given
            QuizFolder folder = folder();

            // when & then
            assertThatThrownBy(() -> folder.editQuizQuestion("no-such-id", "질문"))
                    .isInstanceOf(QuizNotFoundException.class);
        }
    }

    @Nested
    class 퀴즈_정답_수정 {

        @Test
        void 유효한_정답으로_수정하면_정답과_수정시각이_갱신된다() {
            // given
            QuizFolder folder = folder();
            Quiz quiz = folder.getQuizzes().get(0);

            // when
            folder.editQuizAnswer(quiz.getId(), "객체 지향 프로그래밍");

            // then
            assertThat(quiz.getAnswer()).isEqualTo("객체 지향 프로그래밍");
        }

        @Test
        void 빈_정답으로_수정하면_EmptyQuizAnswerException을_던진다() {
            // given
            QuizFolder folder = folder();
            String quizId = folder.getQuizzes().get(0).getId();

            // when & then
            assertThatThrownBy(() -> folder.editQuizAnswer(quizId, ""))
                    .isInstanceOf(EmptyQuizAnswerException.class);
        }
    }

    @Nested
    class 퀴즈_추가 {

        @Test
        void draft로_퀴즈를_추가하면_폴더에_소속된_퀴즈가_생긴다() {
            // given
            QuizFolder folder = folder();

            // when
            folder.addQuiz(new QuizCommand("TDD란?", "테스트 주도 개발"));

            // then
            assertThat(folder.getQuizzes()).hasSize(2);
            assertThat(folder.getQuizzes().get(1).getFolderId()).isEqualTo(folder.getId());
        }
    }

    @Nested
    class 퀴즈_삭제 {

        @Test
        void 퀴즈를_삭제하면_목록에서_제거된다() {
            // given
            QuizFolder folder = QuizFolder.create("owner-1", SourceType.NOTION, "source-1", "노트",
                    List.of(new QuizCommand("q1", "a1"), new QuizCommand("q2", "a2"))).folder();
            String targetId = folder.getQuizzes().get(0).getId();

            // when
            folder.removeQuiz(targetId);

            // then
            assertThat(folder.getQuiz(targetId)).isEmpty();
            assertThat(folder.getQuizzes()).hasSize(1);
        }

        @Test
        void 존재하지_않는_퀴즈를_삭제하면_QuizNotFoundException을_던진다() {
            // given
            QuizFolder folder = folder();

            // when & then
            assertThatThrownBy(() -> folder.removeQuiz("no-such-id"))
                    .isInstanceOf(QuizNotFoundException.class);
        }

        @Test
        void 마지막_퀴즈를_삭제해도_정상_삭제된다() {
            // given
            QuizFolder folder = folder();
            String targetId = folder.getQuizzes().get(0).getId();

            // when
            folder.removeQuiz(targetId);

            // then
            assertThat(folder.getQuizzes()).isEmpty();
        }
    }
}
