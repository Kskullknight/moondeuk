package kr.moondeuk.api.exam.domain;

import kr.moondeuk.api.exam.exception.ExamAlreadyCompletedException;
import kr.moondeuk.api.exam.exception.ExamQuestionNotFoundException;
import kr.moondeuk.api.exam.exception.InvalidChoiceException;
import kr.moondeuk.api.exam.exception.QuestionAlreadyAnsweredException;
import org.junit.jupiter.api.Test;
import java.util.List;
import static org.assertj.core.api.Assertions.*;

class ExamAnswerTest {

    private Exam sample() {
        return Exam.create("o", 1, "n", List.of(
                new SourceQuiz("1", "q1", List.of("보기 A", "보기 B"), "보기 A", "s"),
                new SourceQuiz("2", "q2", List.of("보기 A", "보기 B"), "보기 B", "s")), new FixedShuffler());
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
        exam.answer("1", "보기 A");
        exam.answer("2", "보기 B"); // 전 문항 답변 → 자동 완료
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
    void 이미_답한_문항에_다시_제출하면_QuestionAlreadyAnswered예외를_던지고_답이_유지된다() {
        Exam exam = sample();
        exam.answer("1", "보기 A");

        assertThatThrownBy(() -> exam.answer("1", "보기 B"))
                .isInstanceOf(QuestionAlreadyAnsweredException.class);

        assertThat(question(exam, "1").getSelectedChoice()).isEqualTo("보기 A");
    }

    @Test
    void 미답_문항에_null_선택지를_제출하면_InvalidChoice예외를_던진다() {
        Exam exam = sample();
        assertThatThrownBy(() -> exam.answer("1", null))
                .isInstanceOf(InvalidChoiceException.class);
        assertThat(question(exam, "1").isAnswered()).isFalse();
    }

    @Test
    void 보기에_없는_선택지를_제출하면_InvalidChoice예외를_던진다() {
        Exam exam = sample();
        assertThatThrownBy(() -> exam.answer("1", "없는 보기"))
                .isInstanceOf(InvalidChoiceException.class);
    }

    @Test
    void 잘못된_선택지_제출은_답과_lastActivityAt를_바꾸지_않는다() {
        Exam exam = sample();
        java.time.Instant before = exam.getLastActivityAt();

        assertThatThrownBy(() -> exam.answer("2", "없는 보기"))
                .isInstanceOf(InvalidChoiceException.class);

        assertThat(question(exam, "2").isAnswered()).isFalse();
        assertThat(exam.answeredCount()).isZero();
        assertThat(exam.getLastActivityAt()).isEqualTo(before);
    }

    @Test
    void 답을_제출하면_정오와_정답보기를_담은_피드백을_반환한다() {
        Exam exam = sample();
        AnswerFeedback feedback = exam.answer("1", "보기 B"); // 오답
        assertThat(feedback.quizId()).isEqualTo("1");
        assertThat(feedback.correct()).isFalse();
        assertThat(feedback.correctChoice()).isEqualTo("보기 A");
        assertThat(feedback.examCompleted()).isFalse();
    }

    @Test
    void 마지막_문항에_답하면_자동으로_완료되고_피드백에_표시된다() {
        Exam exam = sample();
        exam.answer("1", "보기 A");
        AnswerFeedback feedback = exam.answer("2", "보기 B");
        assertThat(feedback.examCompleted()).isTrue();
        assertThat(exam.getStatus()).isEqualTo(ExamStatus.COMPLETED);
    }
}
