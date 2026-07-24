package kr.moondeuk.api.review.generation.infrastructure.ai.bedrock;

import kr.moondeuk.api.review.generation.exception.BedrockApiException;
import kr.moondeuk.api.review.generation.exception.QuizJsonParseException;
import kr.moondeuk.api.review.generation.infrastructure.S3.S3ContentReader;
import kr.moondeuk.api.review.generation.infrastructure.ai.QuizPromptProvider;
import kr.moondeuk.api.review.quiz.domain.QuizCommand;
import kr.moondeuk.api.review.quiz.exception.NoValidQuizException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;
import software.amazon.awssdk.awscore.exception.AwsErrorDetails;
import software.amazon.awssdk.awscore.exception.AwsServiceException;
import software.amazon.awssdk.core.exception.SdkClientException;
import software.amazon.awssdk.services.bedrockruntime.BedrockRuntimeClient;
import software.amazon.awssdk.services.bedrockruntime.model.ContentBlock;
import software.amazon.awssdk.services.bedrockruntime.model.ConversationRole;
import software.amazon.awssdk.services.bedrockruntime.model.ConverseOutput;
import software.amazon.awssdk.services.bedrockruntime.model.ConverseRequest;
import software.amazon.awssdk.services.bedrockruntime.model.ConverseResponse;
import software.amazon.awssdk.services.bedrockruntime.model.Message;
import software.amazon.awssdk.services.bedrockruntime.model.StopReason;
import software.amazon.awssdk.services.bedrockruntime.model.ValidationException;

import java.util.List;
import java.util.function.Consumer;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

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

    @Nested
    class Bedrock_호출_실패 {

        private final BedrockRuntimeClient bedrockClient = mock(BedrockRuntimeClient.class);
        private final QuizPromptProvider promptProvider = mock(QuizPromptProvider.class);
        private final S3ContentReader s3ContentReader = mock(S3ContentReader.class);
        private final SdkBedrockLlmClient llmClient = new SdkBedrockLlmClient(
                bedrockClient, promptProvider, s3ContentReader, "test-model-id", 1024);

        @BeforeEach
        void setUp() {
            when(s3ContentReader.download(anyString())).thenReturn("학습 자료".getBytes());
            when(promptProvider.systemPrompt()).thenReturn("system");
            when(promptProvider.userPrompt(anyString())).thenReturn("user");
        }

        private void converse가_던지도록(RuntimeException exception) {
            when(bedrockClient.converse(ArgumentMatchers.<Consumer<ConverseRequest.Builder>>any()))
                    .thenThrow(exception);
        }

        @Test
        void converse가_AwsServiceException을_던지면_에러코드를_메시지에_담아_BedrockApiException으로_감싼다() {
            // given
            ValidationException aws = ValidationException.builder()
                    .message("The provided model identifier is invalid.")
                    .statusCode(400)
                    .awsErrorDetails(AwsErrorDetails.builder()
                            .errorCode("ValidationException")
                            .errorMessage("The provided model identifier is invalid.")
                            .build())
                    .build();
            converse가_던지도록(aws);

            // when & then
            assertThatThrownBy(() -> llmClient.generateQuizCommands("https://bucket/doc.pdf", ""))
                    .isInstanceOf(BedrockApiException.class)
                    .hasMessageContaining("ValidationException")
                    .hasMessageContaining("400")
                    .hasCause(aws);
        }

        @Test
        void awsErrorDetails가_없어도_UNKNOWN_코드로_메시지를_만든다() {
            // given
            AwsServiceException aws = AwsServiceException.builder()
                    .statusCode(500)
                    .build();
            converse가_던지도록(aws);

            // when & then
            assertThatThrownBy(() -> llmClient.generateQuizCommands("https://bucket/doc.pdf", ""))
                    .isInstanceOf(BedrockApiException.class)
                    .hasMessageContaining("UNKNOWN")
                    .hasMessageContaining("500");
        }

        @Test
        void converse가_SdkClientException을_던지면_연결_오류_메시지의_BedrockApiException으로_감싼다() {
            // given
            SdkClientException network = SdkClientException.create("Unable to execute HTTP request");
            converse가_던지도록(network);

            // when & then
            assertThatThrownBy(() -> llmClient.generateQuizCommands("https://bucket/doc.pdf", ""))
                    .isInstanceOf(BedrockApiException.class)
                    .hasMessageContaining("Bedrock 연결 오류")
                    .hasCause(network);
        }
    }

    @Nested
    class 응답_파싱_실패 {

        private final BedrockRuntimeClient bedrockClient = mock(BedrockRuntimeClient.class);
        private final QuizPromptProvider promptProvider = mock(QuizPromptProvider.class);
        private final S3ContentReader s3ContentReader = mock(S3ContentReader.class);
        private final SdkBedrockLlmClient llmClient = new SdkBedrockLlmClient(
                bedrockClient, promptProvider, s3ContentReader, "test-model-id", 1024);

        @BeforeEach
        void setUp() {
            when(s3ContentReader.download(anyString())).thenReturn("학습 자료".getBytes());
            when(promptProvider.systemPrompt()).thenReturn("system");
            when(promptProvider.userPrompt(anyString())).thenReturn("user");
        }

        private void converse가_응답하도록(ConverseResponse response) {
            when(bedrockClient.converse(ArgumentMatchers.<Consumer<ConverseRequest.Builder>>any()))
                    .thenReturn(response);
        }

        @Test
        void 응답_JSON_파싱에_실패하면_중단_사유를_메시지에_담아_QuizJsonParseException을_던진다() {
            // given
            ConverseResponse truncated = ConverseResponse.builder()
                    .output(ConverseOutput.fromMessage(Message.builder()
                            .role(ConversationRole.ASSISTANT)
                            .content(ContentBlock.fromText("{\"quizzes\": ["))
                            .build()))
                    .stopReason(StopReason.MAX_TOKENS)
                    .build();
            converse가_응답하도록(truncated);

            // when & then
            assertThatThrownBy(() -> llmClient.generateQuizCommands("https://bucket/doc.pdf", ""))
                    .isInstanceOf(QuizJsonParseException.class)
                    .hasMessageContaining("max_tokens");
        }
    }
}
