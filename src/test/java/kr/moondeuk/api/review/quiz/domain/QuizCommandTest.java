package kr.moondeuk.api.review.quiz.domain;

import kr.moondeuk.api.review.quiz.exception.EmptyQuizChoicesException;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class QuizCommandTest {

    @Nested
    class 보기_생성 {

        @Test
        void 보기가_null이면_EmptyQuizChoicesException을_던진다() {
            assertThatThrownBy(() -> new QuizCommand("q", "a", null))
                    .isInstanceOf(EmptyQuizChoicesException.class);
        }

        @Test
        void 보기_없는_2인자_생성자는_빈_보기를_가진다() {
            QuizCommand command = new QuizCommand("q", "a");

            assertThat(command.choices()).isEmpty();
        }
    }

    @Nested
    class 객관식_보기_검증 {

        @Test
        void 정답을_포함한_4개_보기는_유효하다() {
            QuizCommand command = new QuizCommand("격리 수준은?", "READ UNCOMMITTED",
                    List.of("READ UNCOMMITTED", "READ COMMITTED", "REPEATABLE READ", "SERIALIZABLE"));

            assertThat(command.hasValidChoices()).isTrue();
        }

        @Test
        void 보기가_비어있으면_유효하지_않다() {
            assertThat(new QuizCommand("q", "a").hasValidChoices()).isFalse();
        }

        @Test
        void 정답이_보기에_없으면_유효하지_않다() {
            QuizCommand command = new QuizCommand("q", "정답",
                    List.of("오답1", "오답2", "오답3", "오답4"));

            assertThat(command.hasValidChoices()).isFalse();
        }

        @Test
        void 보기에_중복이_있으면_유효하지_않다() {
            QuizCommand command = new QuizCommand("q", "a",
                    List.of("a", "b", "b", "c"));

            assertThat(command.hasValidChoices()).isFalse();
        }

        @Test
        void 보기에_공백이_있으면_유효하지_않다() {
            QuizCommand command = new QuizCommand("q", "a",
                    Arrays.asList("a", "b", " ", "c"));

            assertThat(command.hasValidChoices()).isFalse();
        }
    }
}
