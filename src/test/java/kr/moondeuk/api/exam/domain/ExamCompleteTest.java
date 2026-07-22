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
}
