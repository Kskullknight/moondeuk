package kr.moondeuk.api.exam.domain;

import org.junit.jupiter.api.Test;
import java.time.Instant;
import java.util.List;
import static org.assertj.core.api.Assertions.assertThat;

class ExamCompleteTest {

    private Exam sample() {
        List<ExamQuestion> qs = List.of(
                ExamQuestion.reconstitute("1", 0, "q", List.of("a", "b"), "a", "s", "a"),    // 정답
                ExamQuestion.reconstitute("2", 1, "q", List.of("a", "b"), "a", "s", "b"),    // 오답
                ExamQuestion.reconstitute("3", 2, "q", List.of("a", "b"), "a", "s", null));  // 미응답
        return Exam.reconstitute("e1", "o", "이름", ExamStatus.IN_PROGRESS, 1,
                Instant.now(), Instant.now(), qs);
    }

    @Test
    void 완료하면_상태가_COMPLETED이고_정오_집계_결과를_반환한다() {
        Exam exam = sample();
        ExamResult r = exam.complete();
        assertThat(exam.getStatus()).isEqualTo(ExamStatus.COMPLETED);
        assertThat(r.totalCount()).isEqualTo(3);
        assertThat(r.answeredCount()).isEqualTo(2);
        assertThat(r.correctCount()).isEqualTo(1);
        assertThat(r.incorrectCount()).isEqualTo(1);
    }

    @Test
    void 이미_완료된_모의고사를_다시_완료해도_예외없이_같은_결과를_반환한다() {
        Exam exam = sample();
        ExamResult first = exam.complete();
        ExamResult second = exam.complete();
        assertThat(exam.getStatus()).isEqualTo(ExamStatus.COMPLETED);
        assertThat(second).isEqualTo(first);
    }

    @Test
    void 완료하면_lastActivityAt가_갱신된다() {
        Exam exam = sample();
        Instant before = exam.getLastActivityAt();
        exam.complete();
        assertThat(exam.getLastActivityAt()).isAfterOrEqualTo(before);
    }

    @Test
    void 전부_미응답이면_정답도_오답도_0이다() {
        List<ExamQuestion> qs = List.of(
                ExamQuestion.reconstitute("1", 0, "q", List.of("a", "b"), "a", "s", null),
                ExamQuestion.reconstitute("2", 1, "q", List.of("a", "b"), "a", "s", null));
        Exam exam = Exam.reconstitute("e1", "o", "이름", ExamStatus.IN_PROGRESS, 1,
                Instant.now(), Instant.now(), qs);

        ExamResult r = exam.complete();

        assertThat(r.totalCount()).isEqualTo(2);
        assertThat(r.answeredCount()).isZero();
        assertThat(r.correctCount()).isZero();
        assertThat(r.incorrectCount()).isZero();
    }

    @Test
    void 전부_정답이면_오답이_0이다() {
        List<ExamQuestion> qs = List.of(
                ExamQuestion.reconstitute("1", 0, "q", List.of("a", "b"), "a", "s", "a"),
                ExamQuestion.reconstitute("2", 1, "q", List.of("a", "b"), "a", "s", "a"));
        Exam exam = Exam.reconstitute("e1", "o", "이름", ExamStatus.IN_PROGRESS, 1,
                Instant.now(), Instant.now(), qs);

        ExamResult r = exam.complete();

        assertThat(r.correctCount()).isEqualTo(2);
        assertThat(r.incorrectCount()).isZero();
        assertThat(r.answeredCount()).isEqualTo(2);
    }
}
