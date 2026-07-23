package kr.moondeuk.api.exam.domain;

import kr.moondeuk.api.exam.exception.ExamAlreadyCompletedException;
import kr.moondeuk.api.exam.exception.ExamQuestionNotFoundException;
import kr.moondeuk.api.exam.exception.InvalidChoiceException;
import org.junit.jupiter.api.Test;
import java.util.List;
import static org.assertj.core.api.Assertions.*;

class ExamAnswerTest {

    private Exam sample() {
        return Exam.create("o", 1, "n", List.of(
                new QuizSnapshot("1", "q1", List.of("보기 A", "보기 B"), "보기 A", "s"),
                new QuizSnapshot("2", "q2", List.of("보기 A", "보기 B"), "보기 B", "s")), new FixedShuffler());
    }

    private ExamQuestion question(Exam exam, String quizId) {
        return exam.getQuestions().stream()
                .filter(q -> q.getQuizId().equals(quizId)).findFirst().orElseThrow();
    }

    @Test
    void 문항에_선택지를_기록하고_answeredCount가_는다() {
        Exam exam = sample();
        exam.answer("1", "보기 A");
        assertThat(exam.answeredCount()).isEqualTo(1);
        assertThat(question(exam, "1").getSelectedChoice()).isEqualTo("보기 A");
    }

    @Test
    void 정답을_고르면_isCorrect가_참이고_오답이면_거짓이다() {
        Exam exam = sample();
        exam.answer("1", "보기 A"); // 정답
        exam.answer("2", "보기 A"); // 오답 (정답은 보기 B)
        assertThat(question(exam, "1").isCorrect()).isTrue();
        assertThat(question(exam, "2").isCorrect()).isFalse();
    }

    @Test
    void 없는_문항이면_ExamQuestionNotFound() {
        assertThatThrownBy(() -> sample().answer("nope", "보기 A"))
                .isInstanceOf(ExamQuestionNotFoundException.class);
    }

    @Test
    void 완료된_모의고사에_채점하면_ExamAlreadyCompleted() {
        Exam exam = sample();
        exam.complete();
        assertThatThrownBy(() -> exam.answer("1", "보기 A"))
                .isInstanceOf(ExamAlreadyCompletedException.class);
    }

    @Test
    void 채점하면_lastActivityAt가_갱신된다() {
        Exam exam = sample();
        java.time.Instant before = exam.getLastActivityAt();
        exam.answer("1", "보기 A");
        assertThat(exam.getLastActivityAt()).isAfterOrEqualTo(before);
    }

    @Test
    void 같은_문항에_다시_제출하면_답이_교체되고_answeredCount는_그대로다() {
        Exam exam = sample();
        exam.answer("1", "보기 A");
        exam.answer("1", "보기 B");
        assertThat(question(exam, "1").getSelectedChoice()).isEqualTo("보기 B");
        assertThat(exam.answeredCount()).isEqualTo(1);
    }

    @Test
    void null_선택지를_제출하면_InvalidChoice예외를_던지고_기존_답이_유지된다() {
        // 답 선택 해제 기능 없음 — null도 잘못된 입력으로 거부 (2026-07-23 iOS 확인)
        Exam exam = sample();
        exam.answer("1", "보기 A");

        assertThatThrownBy(() -> exam.answer("1", null))
                .isInstanceOf(InvalidChoiceException.class);

        assertThat(question(exam, "1").getSelectedChoice()).isEqualTo("보기 A");
        assertThat(exam.answeredCount()).isEqualTo(1);
    }

    @Test
    void 보기에_없는_선택지를_제출하면_InvalidChoice예외를_던진다() {
        Exam exam = sample();
        assertThatThrownBy(() -> exam.answer("1", "없는 보기"))
                .isInstanceOf(InvalidChoiceException.class);
    }

    @Test
    void 잘못된_선택지_제출은_기존_답과_lastActivityAt를_바꾸지_않는다() {
        Exam exam = sample();
        exam.answer("1", "보기 A");
        java.time.Instant before = exam.getLastActivityAt();

        assertThatThrownBy(() -> exam.answer("1", "없는 보기"))
                .isInstanceOf(InvalidChoiceException.class);

        assertThat(question(exam, "1").getSelectedChoice()).isEqualTo("보기 A");
        assertThat(exam.answeredCount()).isEqualTo(1);
        assertThat(exam.getLastActivityAt()).isEqualTo(before);
    }
}
