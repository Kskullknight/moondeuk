package kr.moondeuk.api.exam.domain;

import kr.moondeuk.api.exam.exception.EmptyExamCreationException;
import org.junit.jupiter.api.Test;
import java.util.List;
import static org.assertj.core.api.Assertions.*;

class ExamCreateTest {

    private static SourceQuiz sourceQuiz(String id) {
        return new SourceQuiz(id, "q-" + id, List.of("a", "b", "c", "d"), "a", "Notion · " + id);
    }

    @Test
    void 스냅샷_목록으로_모의고사를_생성한다() {
        List<SourceQuiz> sourceQuizzes = List.of(sourceQuiz("1"), sourceQuiz("2"), sourceQuiz("3"));

        Exam exam = Exam.create("owner-1", 2, "CS 정리 모의고사", sourceQuizzes, new FixedShuffler());

        assertThat(exam.getId()).isNotBlank();
        assertThat(exam.getOwnerId()).isEqualTo("owner-1");
        assertThat(exam.getName()).isEqualTo("CS 정리 모의고사");
        assertThat(exam.getFolderCount()).isEqualTo(2);
        assertThat(exam.getStatus()).isEqualTo(ExamStatus.IN_PROGRESS);
        assertThat(exam.getCreatedAt()).isNotNull();
        assertThat(exam.getLastActivityAt()).isEqualTo(exam.getCreatedAt());
        assertThat(exam.getQuestions()).hasSize(3);
        assertThat(exam.answeredCount()).isZero();
    }

    @Test
    void 생성시_셔플러_순서대로_order를_0부터_부여한다() {
        List<SourceQuiz> sourceQuizzes = List.of(sourceQuiz("1"), sourceQuiz("2"), sourceQuiz("3"));

        Exam exam = Exam.create("owner-1", 1, "n", sourceQuizzes, new FixedShuffler());

        // FixedShuffler = 뒤집기 → 3,2,1 순서, order 0,1,2
        assertThat(exam.getQuestions())
                .extracting(ExamQuestion::getQuizId, ExamQuestion::getOrder)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple("3", 0),
                        org.assertj.core.groups.Tuple.tuple("2", 1),
                        org.assertj.core.groups.Tuple.tuple("1", 2));
    }

    @Test
    void 문항_스냅샷_내용을_그대로_복사한다() {
        Exam exam = Exam.create("o", 1, "n", List.of(sourceQuiz("1")), new FixedShuffler());
        ExamQuestion q = exam.getQuestions().get(0);
        assertThat(q.getQuestion()).isEqualTo("q-1");
        assertThat(q.getChoices()).containsExactly("a", "b", "c", "d");
        assertThat(q.getAnswer()).isEqualTo("a");
        assertThat(q.getSourceRef()).isEqualTo("Notion · 1");
        assertThat(q.getSelectedChoice()).isNull();
        assertThat(q.isAnswered()).isFalse();
    }

    @Test
    void 빈_스냅샷이면_EmptyExamCreationException을_던진다() {
        assertThatThrownBy(() ->
                Exam.create("o", 1, "n", List.of(), new FixedShuffler()))
                .isInstanceOf(EmptyExamCreationException.class);
    }
}
