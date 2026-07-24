package kr.moondeuk.api.exam.domain;

import kr.moondeuk.api.exam.exception.ExamAlreadyCompletedException;
import org.junit.jupiter.api.Test;
import java.util.List;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ExamCompleteTest {
    private Exam twoQuestions() {
        return Exam.create("o", 1, "n", List.of(
                new SourceQuiz("1", "q1", List.of("보기 A", "보기 B"), 0, "s"),
                new SourceQuiz("2", "q2", List.of("보기 A", "보기 B"), 1, "s")), new FixedShuffler());
    }

    @Test
    void 일부만_답하면_진행중이다() {
        Exam exam = twoQuestions();
        exam.answer("1", 0);
        assertThat(exam.getStatus()).isEqualTo(ExamStatus.IN_PROGRESS);
    }

    @Test
    void 전부_답하면_자동으로_COMPLETED가_된다() {
        Exam exam = twoQuestions();
        exam.answer("1", 0);
        exam.answer("2", 0);
        assertThat(exam.getStatus()).isEqualTo(ExamStatus.COMPLETED);
    }

    @Test
    void 완료된_시험에_답하면_ExamAlreadyCompleted를_던진다() {
        Exam exam = twoQuestions();
        exam.answer("1", 0);
        exam.answer("2", 0);
        assertThatThrownBy(() -> exam.answer("1", 1))
                .isInstanceOf(ExamAlreadyCompletedException.class);
    }
}
