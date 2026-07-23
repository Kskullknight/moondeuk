package kr.moondeuk.api.exam.domain;

import org.junit.jupiter.api.Test;
import java.time.Instant;
import java.util.List;
import static org.assertj.core.api.Assertions.assertThat;

class ExamResultTest {

    private Exam mixedSample() {
        List<ExamQuestion> qs = List.of(
                ExamQuestion.reconstitute("1", 0, "q", List.of("a", "b"), "a", "s", "a"),    // 정답
                ExamQuestion.reconstitute("2", 1, "q", List.of("a", "b"), "a", "s", "a"),    // 정답
                ExamQuestion.reconstitute("3", 2, "q", List.of("a", "b"), "a", "s", "b"),    // 오답
                ExamQuestion.reconstitute("4", 3, "q", List.of("a", "b"), "a", "s", null));  // 미응답
        return Exam.reconstitute("e1", "o", "이름", ExamStatus.IN_PROGRESS, 1,
                Instant.now(), Instant.now(), qs);
    }

    @Test
    void 정오로_집계한다_미응답은_어느쪽도_아님() {
        ExamResult r = ExamResult.from(mixedSample());
        assertThat(r.examId()).isEqualTo("e1");
        assertThat(r.name()).isEqualTo("이름");
        assertThat(r.totalCount()).isEqualTo(4);
        assertThat(r.answeredCount()).isEqualTo(3);
        assertThat(r.correctCount()).isEqualTo(2);
        assertThat(r.incorrectCount()).isEqualTo(1);
    }

    @Test
    void from은_상태를_바꾸지_않는다() {
        Exam exam = mixedSample();
        ExamResult.from(exam);
        assertThat(exam.getStatus()).isEqualTo(ExamStatus.IN_PROGRESS);
    }

    @Test
    void 문항이_없으면_모든_집계가_0이다() {
        Exam exam = Exam.reconstitute("e1", "o", "이름", ExamStatus.IN_PROGRESS, 1,
                Instant.now(), Instant.now(), List.of());

        ExamResult r = ExamResult.from(exam);

        assertThat(r.totalCount()).isZero();
        assertThat(r.answeredCount()).isZero();
        assertThat(r.correctCount()).isZero();
        assertThat(r.incorrectCount()).isZero();
    }
}
