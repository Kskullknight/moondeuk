package kr.moondeuk.api.review.generation.domain.staged;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Test;

import kr.moondeuk.api.review.generation.domain.staged.ChunkOutcome.Concept;
import kr.moondeuk.api.review.generation.domain.staged.ChunkOutcome.GeneratedQuiz;
import kr.moondeuk.api.review.generation.domain.staged.StagedGeneration.Topic;
import kr.moondeuk.api.review.quiz.domain.QuizCommand;

class StagedGenerationTest {

    private static GeneratedQuiz quiz(String question) {
        return new GeneratedQuiz(question, "가", List.of("가", "나", "다", "라"), 1, false, "근거", List.of(3), true);
    }

    @Test
    void 펼치기는_청크순_문항순으로_보기까지_옮긴다() {
        // given
        Concept concept = new Concept(1, "프로세스", "실행 중인 프로그램");
        StagedGeneration generation = new StagedGeneration(List.of(
                new Topic(1, "청크 1", "목표 1", List.of(concept), List.of(quiz("1-1"), quiz("1-2"))),
                new Topic(2, "청크 2", "목표 2", List.of(concept), List.of(quiz("2-1")))));

        // when
        List<QuizCommand> quizzes = generation.quizzes();

        // then
        assertThat(quizzes).extracting(QuizCommand::question).containsExactly("1-1", "1-2", "2-1");
        assertThat(quizzes.get(0).answer()).isEqualTo("가");
        assertThat(quizzes.get(0).choices()).containsExactly("가", "나", "다", "라");
        assertThat(quizzes.get(0).sourceFileId()).isNull();
    }
}
