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

    // DEV-626: 리포트 메타는 withReportMeta 로만 채우고, withSource 가 그 값을 떨어뜨리지 않는다(생성 서비스가 둘 다 거친다).
    @Nested
    class 리포트_메타 {

        @Test
        void 기존_생성자_세_종류는_리포트_메타가_null_이다() {
            assertThat(new QuizCommand("q", "a").topicId()).isNull();
            assertThat(new QuizCommand("q", "a", List.of("a", "b")).evidenceSentence()).isNull();
            assertThat(new QuizCommand("q", "a", List.of("a", "b")).evidencePages()).isNull();
            QuizCommand sixArgs = new QuizCommand("q", "a", List.of("a", "b"), "file-1", "노트", SourceType.FILE);
            assertThat(sixArgs.conceptId()).isNull();
        }

        @Test
        void withSource_는_리포트_메타를_보존한다() {
            QuizCommand tagged = new QuizCommand("q", "a", List.of("a", "b"))
                    .withReportMeta("topic-1", "concept-1", "근거 문장", List.of(3, 4))
                    .withSource("file-1", "노트.pdf", SourceType.FILE);

            assertThat(tagged.sourceFileId()).isEqualTo("file-1");
            assertThat(tagged.topicId()).isEqualTo("topic-1");
            assertThat(tagged.conceptId()).isEqualTo("concept-1");
            assertThat(tagged.evidenceSentence()).isEqualTo("근거 문장");
            assertThat(tagged.evidencePages()).containsExactly(3, 4);
        }

        @Test
        void withReportMeta_는_출처를_보존하고_개념은_null_일_수_있다() {
            QuizCommand tagged = new QuizCommand("q", "a", List.of("a", "b"), "file-1", "노트", SourceType.FILE)
                    .withReportMeta("topic-1", null, "문장", List.of());

            assertThat(tagged.sourceName()).isEqualTo("노트");
            assertThat(tagged.topicId()).isEqualTo("topic-1");
            assertThat(tagged.conceptId()).isNull();
        }
    }
}
