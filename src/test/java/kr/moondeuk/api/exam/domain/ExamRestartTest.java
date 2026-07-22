package kr.moondeuk.api.exam.domain;

import org.junit.jupiter.api.Test;
import java.util.List;
import static org.assertj.core.api.Assertions.assertThat;

class ExamRestartTest {

    private Exam sample() {
        return Exam.create("o", 1, "n", List.of(
                new QuizSnapshot("1", "q1", List.of("보기 A", "보기 B"), "보기 A", "s"),
                new QuizSnapshot("2", "q2", List.of("보기 A", "보기 B"), "보기 B", "s")), new FixedShuffler());
    }

    @Test
    void 재시작하면_모든_선택이_초기화되고_진행중이_된다() {
        Exam exam = sample();
        exam.answer("1", "보기 A");
        exam.complete();

        exam.restart();

        assertThat(exam.answeredCount()).isZero();
        assertThat(exam.getStatus()).isEqualTo(ExamStatus.IN_PROGRESS);
        assertThat(exam.getQuestions()).allSatisfy(q -> assertThat(q.getSelectedChoice()).isNull());
    }
}
