package kr.moondeuk.api.review.generation.infrastructure.ai.bedrock;

import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.api.trace.Tracer;
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;
import kr.moondeuk.api.review.generation.exception.BedrockApiException;
import kr.moondeuk.api.review.generation.exception.EmptyQuizSourceException;
import kr.moondeuk.api.review.generation.exception.QuizJsonParseException;
import kr.moondeuk.api.review.generation.infrastructure.S3.S3ContentReader;
import kr.moondeuk.api.review.generation.infrastructure.ai.QuizPromptProvider;
import kr.moondeuk.api.review.quiz.domain.QuizCommand;
import kr.moondeuk.api.review.quiz.exception.NoValidQuizException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;
import org.slf4j.MDC;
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
import software.amazon.awssdk.services.bedrockruntime.model.TokenUsage;
import software.amazon.awssdk.services.bedrockruntime.model.ValidationException;

import java.util.List;
import java.util.function.Consumer;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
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
    class LLM_호출_스팬_계측 {

        private final BedrockRuntimeClient bedrockClient = mock(BedrockRuntimeClient.class);
        private final QuizPromptProvider promptProvider = mock(QuizPromptProvider.class);
        private final S3ContentReader s3ContentReader = mock(S3ContentReader.class);
        private final InMemorySpanExporter spanExporter = InMemorySpanExporter.create();
        private final Tracer tracer = SdkTracerProvider.builder()
                .addSpanProcessor(SimpleSpanProcessor.create(spanExporter))
                .build()
                .get("test");
        private final SdkBedrockLlmClient llmClient = new SdkBedrockLlmClient(
                bedrockClient, promptProvider, s3ContentReader, tracer, "test-model-id", 1024, false);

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

        private static ConverseResponse 정상_응답(String quizzesJson, TokenUsage usage) {
            return ConverseResponse.builder()
                    .output(ConverseOutput.fromMessage(Message.builder()
                            .role(ConversationRole.ASSISTANT)
                            .content(ContentBlock.fromText(quizzesJson))
                            .build()))
                    .stopReason(StopReason.END_TURN)
                    .usage(usage)
                    .build();
        }

        private static String 퀴즈_JSON(int count) {
            StringBuilder items = new StringBuilder();
            for (int i = 1; i <= count; i++) {
                if (i > 1) {
                    items.append(",");
                }
                items.append("""
                        {"question": "질문 %d", "answer": "정답 %d",
                         "choices": ["정답 %d", "오답A%d", "오답B%d", "오답C%d"]}
                        """.formatted(i, i, i, i, i, i));
            }
            return "{\"quizzes\": [" + items + "]}";
        }

        private SpanData 유일한_스팬() {
            List<SpanData> spans = spanExporter.getFinishedSpanItems();
            assertThat(spans).hasSize(1);
            return spans.get(0);
        }

        private static TokenUsage 기본_사용량() {
            return TokenUsage.builder().inputTokens(100).outputTokens(50).totalTokens(150).build();
        }

        @Test
        void converse_성공_시_gen_ai_토큰_사용량_태그를_스팬에_기록한다() {
            // given
            converse가_응답하도록(정상_응답(퀴즈_JSON(1), TokenUsage.builder()
                    .inputTokens(18734).outputTokens(1592).totalTokens(20326).build()));

            // when
            llmClient.generateQuizCommands("https://bucket/doc.pdf", "");

            // then
            SpanData span = 유일한_스팬();
            assertThat(span.getName()).isEqualTo("chat test-model-id");
            assertThat(span.getAttributes().get(AttributeKey.stringKey("gen_ai.system"))).isEqualTo("aws.bedrock");
            assertThat(span.getAttributes().get(AttributeKey.stringKey("gen_ai.operation.name"))).isEqualTo("chat");
            assertThat(span.getAttributes().get(AttributeKey.stringKey("gen_ai.request.model"))).isEqualTo("test-model-id");
            assertThat(span.getAttributes().get(AttributeKey.longKey("gen_ai.request.max_tokens"))).isEqualTo(1024L);
            assertThat(span.getAttributes().get(AttributeKey.longKey("gen_ai.usage.input_tokens"))).isEqualTo(18734L);
            assertThat(span.getAttributes().get(AttributeKey.longKey("gen_ai.usage.output_tokens"))).isEqualTo(1592L);
            assertThat(span.getAttributes().get(AttributeKey.longKey("gen_ai.usage.total_tokens"))).isEqualTo(20326L);
            assertThat(span.getAttributes().get(AttributeKey.stringKey("gen_ai.response.finish_reasons"))).isEqualTo("end_turn");
        }

        @Test
        void LangSmith_가격표_매칭용_ls_provider를_스팬에_기록한다() {
            // given
            converse가_응답하도록(정상_응답(퀴즈_JSON(1), 기본_사용량()));

            // when
            llmClient.generateQuizCommands("https://bucket/doc.pdf", "");

            // then
            SpanData span = 유일한_스팬();
            assertThat(span.getAttributes().get(AttributeKey.stringKey("langsmith.metadata.ls_provider")))
                    .isEqualTo("amazon_bedrock");
        }

        @Test
        void 첨부_문서의_이름_포맷_크기를_스팬에_기록한다() {
            // given
            when(s3ContentReader.download(anyString())).thenReturn(new byte[123]);
            converse가_응답하도록(정상_응답(퀴즈_JSON(1), 기본_사용량()));
            String presignedUrl =
                    "https://bucket.s3.amazonaws.com/uploads/42/%EC%8A%A4%ED%94%84%EB%A7%81-%EC%A0%95%EB%A6%AC.pdf"
                            + "?X-Amz-Signature=secret-signature";

            // when
            llmClient.generateQuizCommands(presignedUrl, "");

            // then
            SpanData span = 유일한_스팬();
            assertThat(span.getAttributes().get(AttributeKey.stringKey("langsmith.metadata.document_name")))
                    .isEqualTo("스프링-정리.pdf");
            assertThat(span.getAttributes().get(AttributeKey.stringKey("langsmith.metadata.document_format")))
                    .isEqualTo("pdf");
            assertThat(span.getAttributes().get(AttributeKey.longKey("langsmith.metadata.document_size_bytes")))
                    .isEqualTo(123L);
        }

        @Test
        void 생성_문항_수와_드롭된_문항_수를_스팬에_기록한다() {
            // given — 유효 2문항 + 보기 3개짜리 불량 1문항
            String json = """
                    {"quizzes": [
                      {"question": "질문 1", "answer": "정답 1", "choices": ["정답 1", "오답A1", "오답B1", "오답C1"]},
                      {"question": "질문 2", "answer": "정답 2", "choices": ["정답 2", "오답A2", "오답B2", "오답C2"]},
                      {"question": "불량", "answer": "정답", "choices": ["정답", "오답A", "오답B"]}
                    ]}
                    """;
            converse가_응답하도록(정상_응답(json, 기본_사용량()));

            // when
            llmClient.generateQuizCommands("https://bucket/doc.pdf", "");

            // then
            SpanData span = 유일한_스팬();
            assertThat(span.getAttributes().get(AttributeKey.longKey("langsmith.metadata.quiz_count")))
                    .isEqualTo(2L);
            assertThat(span.getAttributes().get(AttributeKey.longKey("langsmith.metadata.quiz_dropped_count")))
                    .isEqualTo(1L);
        }

        @Test
        void 다운로드_시간과_Bedrock_호출_시간을_스팬에_기록한다() {
            // given
            converse가_응답하도록(정상_응답(퀴즈_JSON(1), 기본_사용량()));

            // when
            llmClient.generateQuizCommands("https://bucket/doc.pdf", "");

            // then
            SpanData span = 유일한_스팬();
            assertThat(span.getAttributes().get(AttributeKey.longKey("langsmith.metadata.download_ms")))
                    .isNotNull()
                    .isGreaterThanOrEqualTo(0L);
            assertThat(span.getAttributes().get(AttributeKey.longKey("langsmith.metadata.bedrock_ms")))
                    .isNotNull()
                    .isGreaterThanOrEqualTo(0L);
        }

        @Test
        void 빈_문서면_Bedrock을_호출하지_않고_EmptyQuizSourceException을_던진다() {
            // given
            when(s3ContentReader.download(anyString())).thenReturn(new byte[0]);

            // when & then
            assertThatThrownBy(() -> llmClient.generateQuizCommands("https://bucket/doc.pdf", ""))
                    .isInstanceOf(EmptyQuizSourceException.class);
            verifyNoInteractions(bedrockClient);
            SpanData span = 유일한_스팬();
            assertThat(span.getStatus().getStatusCode()).isEqualTo(StatusCode.ERROR);
            assertThat(span.getAttributes().get(AttributeKey.stringKey("error.type")))
                    .isEqualTo("EmptyQuizSourceException");
        }

        @Test
        void 공백만_있는_MD_문서도_빈_문서로_거부한다() {
            // given
            when(s3ContentReader.download(anyString())).thenReturn("  \n\n  ".getBytes());

            // when & then
            assertThatThrownBy(() -> llmClient.generateQuizCommands("https://bucket/note.md", ""))
                    .isInstanceOf(EmptyQuizSourceException.class);
            verifyNoInteractions(bedrockClient);
        }

        @Test
        void 내용이_있는_MD_문서는_거부하지_않는다() {
            // given
            when(s3ContentReader.download(anyString())).thenReturn("# 학습 자료".getBytes());
            converse가_응답하도록(정상_응답(퀴즈_JSON(1), 기본_사용량()));

            // when
            List<QuizCommand> commands = llmClient.generateQuizCommands("https://bucket/note.md", "");

            // then
            assertThat(commands).hasSize(1);
        }

        @Test
        void converse_실패_시_오류_유형과_AWS_코드_HTTP_상태를_스팬에_기록한다() {
            // given
            ValidationException aws = ValidationException.builder()
                    .message("Too many requests.")
                    .statusCode(429)
                    .awsErrorDetails(AwsErrorDetails.builder()
                            .errorCode("ThrottlingException")
                            .errorMessage("Too many requests.")
                            .build())
                    .build();
            when(bedrockClient.converse(ArgumentMatchers.<Consumer<ConverseRequest.Builder>>any()))
                    .thenThrow(aws);

            // when & then
            assertThatThrownBy(() -> llmClient.generateQuizCommands("https://bucket/doc.pdf", ""))
                    .isInstanceOf(BedrockApiException.class);
            SpanData span = 유일한_스팬();
            assertThat(span.getStatus().getStatusCode()).isEqualTo(StatusCode.ERROR);
            assertThat(span.getAttributes().get(AttributeKey.stringKey("error.type")))
                    .isEqualTo("BedrockApiException");
            assertThat(span.getAttributes().get(AttributeKey.stringKey("langsmith.metadata.aws_error_code")))
                    .isEqualTo("ThrottlingException");
            assertThat(span.getAttributes().get(AttributeKey.longKey("langsmith.metadata.http_status")))
                    .isEqualTo(429L);
            assertThat(span.getEvents())
                    .anySatisfy(event -> assertThat(event.getName()).isEqualTo("exception"));
        }

        @Test
        void captureContent_활성_시_프롬프트와_응답_원문을_스팬에_기록한다() {
            // given
            SdkBedrockLlmClient capturingClient = new SdkBedrockLlmClient(
                    bedrockClient, promptProvider, s3ContentReader, tracer, "test-model-id", 1024, true);
            String json = 퀴즈_JSON(1);
            converse가_응답하도록(정상_응답(json, 기본_사용량()));

            // when
            capturingClient.generateQuizCommands("https://bucket/doc.pdf", "");

            // then
            SpanData span = 유일한_스팬();
            assertThat(span.getAttributes().get(AttributeKey.stringKey("gen_ai.prompt")))
                    .isEqualTo("system\n\nuser");
            assertThat(span.getAttributes().get(AttributeKey.stringKey("gen_ai.completion")))
                    .isEqualTo(json);
        }

        @Test
        void 기본값에서는_프롬프트와_응답_원문을_스팬에_담지_않는다() {
            // given — llmClient는 captureContent=false로 생성됨
            converse가_응답하도록(정상_응답(퀴즈_JSON(1), 기본_사용량()));

            // when
            llmClient.generateQuizCommands("https://bucket/doc.pdf", "");

            // then
            SpanData span = 유일한_스팬();
            assertThat(span.getAttributes().get(AttributeKey.stringKey("gen_ai.prompt"))).isNull();
            assertThat(span.getAttributes().get(AttributeKey.stringKey("gen_ai.completion"))).isNull();
        }

        @Test
        void MDC의_traceId를_스팬에_실어_애플리케이션_로그와_교차_추적할_수_있다() {
            // given
            converse가_응답하도록(정상_응답(퀴즈_JSON(1), 기본_사용량()));
            MDC.put("traceId", "0af7651916cd43dd");

            // when
            try {
                llmClient.generateQuizCommands("https://bucket/doc.pdf", "");
            } finally {
                MDC.remove("traceId");
            }

            // then
            SpanData span = 유일한_스팬();
            assertThat(span.getAttributes().get(AttributeKey.stringKey("langsmith.metadata.app_trace_id")))
                    .isEqualTo("0af7651916cd43dd");
        }
    }

    @Nested
    class Bedrock_호출_실패 {

        private final BedrockRuntimeClient bedrockClient = mock(BedrockRuntimeClient.class);
        private final QuizPromptProvider promptProvider = mock(QuizPromptProvider.class);
        private final S3ContentReader s3ContentReader = mock(S3ContentReader.class);
        private final SdkBedrockLlmClient llmClient = new SdkBedrockLlmClient(
                bedrockClient, promptProvider, s3ContentReader,
                OpenTelemetry.noop().getTracer("test"), "test-model-id", 1024, false);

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
                bedrockClient, promptProvider, s3ContentReader,
                OpenTelemetry.noop().getTracer("test"), "test-model-id", 1024, false);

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
