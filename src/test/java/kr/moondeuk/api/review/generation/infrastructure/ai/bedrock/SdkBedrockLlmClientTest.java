package kr.moondeuk.api.review.generation.infrastructure.ai.bedrock;

import kr.moondeuk.api.review.quiz.domain.QuizCommand;
import kr.moondeuk.api.review.quiz.exception.NoValidQuizException;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SdkBedrockLlmClientTest {

    private static QuizCommand quiz(String question, String answer, List<String> choices) {
        return new QuizCommand(question, answer, choices);
    }

    private static QuizCommand validQuiz(int index) {
        return quiz("질문 " + index, "정답 " + index,
                List.of("정답 " + index, "오답A" + index, "오답B" + index, "오답C" + index));
    }

    @Test
    void 스키마에_Bedrock_미지원_배열_제약_키워드가_없다() {
        assertThat(SdkBedrockLlmClient.QUIZZES_SCHEMA)
                .doesNotContain("maxItems")
                .doesNotContain("minItems");
    }

    @Test
    void sanitize_보기_4개가_아닌_문항은_제외한다() {
        QuizCommand threeChoices = quiz("질문", "정답", List.of("정답", "오답A", "오답B"));
        QuizCommand valid = validQuiz(1);

        List<QuizCommand> result = SdkBedrockLlmClient.sanitize(List.of(threeChoices, valid));

        assertThat(result).containsExactly(valid);
    }

    @Test
    void sanitize_정답이_보기에_없는_문항은_제외한다() {
        QuizCommand answerNotInChoices = quiz("질문", "정답",
                List.of("오답A", "오답B", "오답C", "오답D"));
        QuizCommand valid = validQuiz(1);

        List<QuizCommand> result = SdkBedrockLlmClient.sanitize(List.of(answerNotInChoices, valid));

        assertThat(result).containsExactly(valid);
    }

    @Test
    void sanitize_15문항_초과분은_절단한다() {
        List<QuizCommand> twenty = IntStream.rangeClosed(1, 20)
                .mapToObj(SdkBedrockLlmClientTest::validQuiz)
                .toList();

        List<QuizCommand> result = SdkBedrockLlmClient.sanitize(twenty);

        assertThat(result).hasSize(15);
        assertThat(result.get(0).question()).isEqualTo("질문 1");
    }

    @Test
    void sanitize_유효한_문항이_하나도_없으면_NoValidQuiz예외를_던진다() {
        QuizCommand invalid = quiz("질문", "정답", List.of("오답A", "오답B", "오답C", "오답D"));

        assertThatThrownBy(() -> SdkBedrockLlmClient.sanitize(List.of(invalid)))
                .isInstanceOf(NoValidQuizException.class);
    }
}
