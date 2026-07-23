package kr.moondeuk.api.exam.domain;

import org.junit.jupiter.api.Test;
import java.util.List;
import static org.assertj.core.api.Assertions.assertThat;

class ExamRestartTest {

    private Exam sample() {
        return Exam.create("o", 1, "n", List.of(
                new SourceQuiz("1", "q1", List.of("보기 A", "보기 B"), "보기 A", "s"),
                new SourceQuiz("2", "q2", List.of("보기 A", "보기 B"), "보기 B", "s")), new FixedShuffler());
    }

    @Test
    void 재시작하면_모든_선택이_초기화되고_진행중이_된다() {
        Exam exam = sample();
        exam.answer("1", "보기 A");
        exam.answer("2", "보기 B");  // 전부 답 → 자동 완료

        exam.restart();

        assertThat(exam.answeredCount()).isZero();
        assertThat(exam.getStatus()).isEqualTo(ExamStatus.IN_PROGRESS);
        assertThat(exam.getQuestions()).allSatisfy(q -> assertThat(q.getSelectedChoice()).isNull());
    }

    @Test
    void 재시작한_모의고사에는_다시_답안을_제출할_수_있다() {
        Exam exam = sample();
        exam.answer("1", "보기 A");
        exam.answer("2", "보기 B");  // 전부 답 → 자동 완료
        exam.restart();

        exam.answer("1", "보기 B");

        assertThat(exam.answeredCount()).isEqualTo(1);
    }

    @Test
    void 진행중인_모의고사도_재시작하면_답안이_초기화된다() {
        Exam exam = sample();
        exam.answer("1", "보기 A");

        exam.restart();

        assertThat(exam.answeredCount()).isZero();
        assertThat(exam.getStatus()).isEqualTo(ExamStatus.IN_PROGRESS);
    }

    @Test
    void 재시작해도_문항_구성과_순서는_유지된다() {
        Exam exam = sample();
        List<String> before = exam.getQuestions().stream().map(ExamQuestion::getQuizId).toList();
        exam.answer("1", "보기 A");
        exam.answer("2", "보기 B");  // 전부 답 → 자동 완료

        exam.restart();

        assertThat(exam.getQuestions().stream().map(ExamQuestion::getQuizId).toList())
                .isEqualTo(before);
    }

    @Test
    void 재시작하면_lastActivityAt가_갱신된다() {
        Exam exam = sample();
        java.time.Instant before = exam.getLastActivityAt();

        exam.restart();

        assertThat(exam.getLastActivityAt()).isAfterOrEqualTo(before);
    }
}
