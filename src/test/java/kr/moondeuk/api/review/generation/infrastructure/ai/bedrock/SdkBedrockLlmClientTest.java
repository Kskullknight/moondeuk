package kr.moondeuk.api.review.generation.infrastructure.ai.bedrock;

import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.api.common.AttributeKey;
import software.amazon.awssdk.services.bedrockruntime.model.OutputFormatType;
import software.amazon.awssdk.services.bedrockruntime.model.OutputConfig;
import kr.moondeuk.api.review.generation.infrastructure.ai.LlmSchemas;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.api.trace.Tracer;
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;
import kr.moondeuk.api.review.generation.exception.BedrockApiException;
import kr.moondeuk.api.content.exception.OfficeDocumentParseException;
import kr.moondeuk.api.review.generation.exception.EmptyQuizSourceException;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import kr.moondeuk.api.review.generation.exception.QuizJsonParseException;
import kr.moondeuk.api.review.generation.infrastructure.S3.S3ContentReader;
import kr.moondeuk.api.content.domain.ImageDeliveryLimits;
import kr.moondeuk.api.content.domain.ImageType;
import kr.moondeuk.api.review.generation.infrastructure.ai.GenerationRetry;
import kr.moondeuk.api.review.generation.infrastructure.ai.LlmSpanMetadata;
import kr.moondeuk.api.review.generation.infrastructure.ai.QuizPromptProvider;
import kr.moondeuk.api.review.generation.infrastructure.ai.QuizSourceDocument;
import kr.moondeuk.api.review.generation.infrastructure.ai.QuizSourceImage;
import kr.moondeuk.api.review.quiz.domain.QuizCommand;
import kr.moondeuk.api.review.quiz.exception.NoValidQuizException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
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
import software.amazon.awssdk.services.bedrockruntime.model.DocumentFormat;
import software.amazon.awssdk.services.bedrockruntime.model.ImageFormat;
import software.amazon.awssdk.services.bedrockruntime.model.Message;
import software.amazon.awssdk.services.bedrockruntime.model.StopReason;
import software.amazon.awssdk.services.bedrockruntime.model.TokenUsage;
import software.amazon.awssdk.services.bedrockruntime.model.ValidationException;

import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class SdkBedrockLlmClientTest {

    // 기존 테스트는 재시도 없이 단일 호출 전제 — 재시도 동작은 생성_호출_재시도 에서만 검증한다 (DEV-576)
    private static final GenerationRetry NO_RETRY =
            new GenerationRetry(0, java.time.Duration.ZERO, new io.micrometer.core.instrument.simple.SimpleMeterRegistry());

    static final ImageDeliveryLimits LIMITS = new ImageDeliveryLimits(8000, 3_932_160L, 20);

    // 기존 LangSmith 내보내기 계약 유지 검증용 — provider별 네임스페이스는 LlmSpanMetadata가 주입한다
    static final LlmSpanMetadata LANGSMITH_METADATA =
            new LlmSpanMetadata("langsmith.metadata.", Map.of("ls_provider", "amazon_bedrock"));

    private static QuizCommand quiz(String question, String answer, List<String> choices) {
        return new QuizCommand(question, answer, choices);
    }

    private static QuizCommand validQuiz(int index) {
        return quiz("질문 " + index, "정답 " + index,
                List.of("정답 " + index, "오답A" + index, "오답B" + index, "오답C" + index));
    }

    // 생성 호출 재시도(DEV-576) — 일시 오류면 converse 만 다시 부르고, 준비 단계(S3 다운로드)는 반복하지 않는다
    @Nested
    class 생성_호출_재시도 {

        private final BedrockRuntimeClient bedrockClient = mock(BedrockRuntimeClient.class);
        private final QuizPromptProvider promptProvider = mock(QuizPromptProvider.class);
        private final S3ContentReader s3ContentReader = mock(S3ContentReader.class);
        private final Tracer tracer = SdkTracerProvider.builder().build().get("test");
        private final io.micrometer.core.instrument.simple.SimpleMeterRegistry meterRegistry =
                new io.micrometer.core.instrument.simple.SimpleMeterRegistry();
        private final SdkBedrockLlmClient llmClient = new SdkBedrockLlmClient(
                bedrockClient, promptProvider, s3ContentReader, tracer, LANGSMITH_METADATA,
                1024, 8192, false, LIMITS,
                new GenerationRetry(2, java.time.Duration.ZERO, meterRegistry));

        @BeforeEach
        void setUp() {
            when(s3ContentReader.download(anyString())).thenReturn("학습 자료".getBytes());
            when(promptProvider.systemPrompt()).thenReturn("system");
            when(promptProvider.userPrompt(anyString())).thenReturn("user");
        }

        private ConverseResponse 정상_응답() {
            return ConverseResponse.builder()
                    .output(ConverseOutput.fromMessage(Message.builder()
                            .role(ConversationRole.ASSISTANT)
                            .content(ContentBlock.fromText(
                                    "{\"quizzes\": [{\"question\": \"q\", \"answer\": \"a\","
                                            + " \"choices\": [\"a\", \"b\", \"c\", \"d\"]}]}"))
                            .build()))
                    .stopReason(StopReason.END_TURN)
                    .usage(TokenUsage.builder().inputTokens(1).outputTokens(1).totalTokens(2).build())
                    .build();
        }

        @Test
        void 스로틀_한_번_뒤_성공하면_결과를_돌려주고_문서_다운로드는_반복하지_않는다() {
            when(bedrockClient.converse(ArgumentMatchers.<Consumer<ConverseRequest.Builder>>any()))
                    .thenThrow(software.amazon.awssdk.services.bedrockruntime.model.ThrottlingException.builder()
                            .statusCode(429).message("Too many requests").build())
                    .thenReturn(정상_응답());

            List<QuizCommand> quizzes = llmClient.generateQuizCommands("test-model-id", QuizSourceDocument.withoutImages("https://bucket/doc.md"), "");

            assertThat(quizzes).hasSize(1);
            verify(bedrockClient, times(2)).converse(ArgumentMatchers.<Consumer<ConverseRequest.Builder>>any());
            verify(s3ContentReader, times(1)).download(anyString());
            assertThat(meterRegistry.counter("quiz.generation.retried", "operation", "generate", "reason", "throttle")
                    .count()).isEqualTo(1);
        }

        @Test
        void 입력_거부_400_은_한_번만_부르고_BedrockApiException_으로_실패한다() {
            when(bedrockClient.converse(ArgumentMatchers.<Consumer<ConverseRequest.Builder>>any()))
                    .thenThrow(software.amazon.awssdk.services.bedrockruntime.model.ValidationException.builder()
                            .statusCode(400).message("invalid").build());

            assertThatThrownBy(() -> llmClient.generateQuizCommands("test-model-id", QuizSourceDocument.withoutImages("https://bucket/doc.md"), ""))
                    .isInstanceOf(kr.moondeuk.api.review.generation.exception.BedrockApiException.class);
            verify(bedrockClient, times(1)).converse(ArgumentMatchers.<Consumer<ConverseRequest.Builder>>any());
        }

        @Test
        void 요약_호출도_스로틀이면_재시도한다() {
            ConverseResponse summary = ConverseResponse.builder()
                    .output(ConverseOutput.fromMessage(Message.builder()
                            .role(ConversationRole.ASSISTANT).content(ContentBlock.fromText("요약")).build()))
                    .stopReason(StopReason.END_TURN)
                    .usage(TokenUsage.builder().inputTokens(1).outputTokens(1).totalTokens(2).build())
                    .build();
            when(bedrockClient.converse(ArgumentMatchers.<Consumer<ConverseRequest.Builder>>any()))
                    .thenThrow(software.amazon.awssdk.services.bedrockruntime.model.ThrottlingException.builder()
                            .statusCode(429).message("Too many requests").build())
                    .thenReturn(summary);

            assertThat(llmClient.summarize("model", "system", "user", 100)).isEqualTo("요약");
            verify(bedrockClient, times(2)).converse(ArgumentMatchers.<Consumer<ConverseRequest.Builder>>any());
            assertThat(meterRegistry.counter("quiz.generation.retried", "operation", "summarize", "reason", "throttle")
                    .count()).isEqualTo(1);
        }

        // DEV-596 — 운영 클러스터 생성이 쓰는 마크다운 생성도 OpenAI 와 같은 규칙으로 재시도한다(예전엔 재시도 없이 파일 실패)
        @Test
        void 마크다운_생성도_스로틀이면_재시도한다() {
            when(bedrockClient.converse(ArgumentMatchers.<Consumer<ConverseRequest.Builder>>any()))
                    .thenThrow(software.amazon.awssdk.services.bedrockruntime.model.ThrottlingException.builder()
                            .statusCode(429).message("Too many requests").build())
                    .thenReturn(정상_응답());

            List<QuizCommand> quizzes = llmClient.generateQuizCommandsFromMarkdown("gen-model", "# 자료", "정확히 1문제");

            assertThat(quizzes).hasSize(1);
            verify(bedrockClient, times(2)).converse(ArgumentMatchers.<Consumer<ConverseRequest.Builder>>any());
            assertThat(meterRegistry.counter("quiz.generation.retried", "operation", "generate", "reason", "throttle")
                    .count()).isEqualTo(1);
        }

        @Test
        void 중요도_평가도_5xx_면_재시도한다() {
            ConverseResponse importance = ConverseResponse.builder()
                    .output(ConverseOutput.fromMessage(Message.builder()
                            .role(ConversationRole.ASSISTANT)
                            .content(ContentBlock.fromText(
                                    "{\"segments\": [{\"segment\": 1, \"weight\": 5, \"reason\": \"핵심\"}]}"))
                            .build()))
                    .stopReason(StopReason.END_TURN)
                    .usage(TokenUsage.builder().inputTokens(1).outputTokens(1).totalTokens(2).build())
                    .build();
            when(bedrockClient.converse(ArgumentMatchers.<Consumer<ConverseRequest.Builder>>any()))
                    .thenThrow((software.amazon.awssdk.services.bedrockruntime.model.BedrockRuntimeException)
                            software.amazon.awssdk.services.bedrockruntime.model.BedrockRuntimeException.builder()
                                    .statusCode(503).message("Service unavailable").build())
                    .thenReturn(importance);

            assertThat(llmClient.rateSegments("gen-model", "system", "user", 1)).hasSize(1);
            verify(bedrockClient, times(2)).converse(ArgumentMatchers.<Consumer<ConverseRequest.Builder>>any());
            assertThat(meterRegistry.counter("quiz.generation.retried", "operation", "rate_segments", "reason",
                    "server_error").count()).isEqualTo(1);
        }

        // 워크벤치 개념 실험용 구조화 호출 — 스키마 이름·호출별 출력 상한을 요청에 싣고 응답 JSON 을 그대로 돌려준다
        @Test
        void 구조화_호출은_스키마_이름과_호출별_출력_상한을_요청에_싣고_JSON_을_그대로_돌려준다() {
            String json = "{\"groups\": [{\"name\": \"PCB\", \"definition\": \"d\", \"members\": [1, 2]}]}";
            when(bedrockClient.converse(ArgumentMatchers.<Consumer<ConverseRequest.Builder>>any()))
                    .thenReturn(ConverseResponse.builder()
                            .output(ConverseOutput.fromMessage(Message.builder()
                                    .role(ConversationRole.ASSISTANT)
                                    .content(ContentBlock.fromText(json))
                                    .build()))
                            .stopReason(StopReason.END_TURN)
                            .usage(TokenUsage.builder().inputTokens(1).outputTokens(1).totalTokens(2).build())
                            .build());

            String result = llmClient.completeStructured("gen-model", "system", "user", "concept_merge",
                    LlmSchemas.CONCEPT_MERGE_SCHEMA, 777);

            assertThat(result).isEqualTo(json);
            ArgumentCaptor<Consumer<ConverseRequest.Builder>> captor = ArgumentCaptor.forClass(Consumer.class);
            verify(bedrockClient).converse(captor.capture());
            ConverseRequest.Builder builder = ConverseRequest.builder();
            captor.getValue().accept(builder);
            ConverseRequest request = builder.build();
            assertThat(request.inferenceConfig().maxTokens()).isEqualTo(777);
            assertThat(request.outputConfig().textFormat().structure().jsonSchema().name()).isEqualTo("concept_merge");
        }

        @Test
        void 구조화_호출_응답에_텍스트_블록이_없으면_파싱_예외() {
            when(bedrockClient.converse(ArgumentMatchers.<Consumer<ConverseRequest.Builder>>any()))
                    .thenReturn(ConverseResponse.builder()
                            .output(ConverseOutput.fromMessage(Message.builder()
                                    .role(ConversationRole.ASSISTANT)
                                    .content(ContentBlock.fromText(""))
                                    .build()))
                            .stopReason(StopReason.MAX_TOKENS)
                            .usage(TokenUsage.builder().inputTokens(1).outputTokens(1).totalTokens(2).build())
                            .build());

            assertThatThrownBy(() -> llmClient.completeStructured("gen-model", "system", "user", "x",
                    LlmSchemas.CONCEPT_MERGE_SCHEMA, 10))
                    .isInstanceOf(QuizJsonParseException.class);
        }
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
                bedrockClient, promptProvider, s3ContentReader, tracer, LANGSMITH_METADATA,
                1024, 8192, false, LIMITS, NO_RETRY);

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
        void 구조화_호출의_스팬_이름은_스키마_이름과_모델이다() {
            // given — 단계들(route·concept·generate·filter)이 모두 completeStructured 를 쓰므로 스키마 이름이 용도를 가른다
            converse가_응답하도록(정상_응답("{\"groups\":[]}", 기본_사용량()));

            // when
            llmClient.completeStructured("test-model-id", "system", "user", "knowledge_type",
                    LlmSchemas.CONCEPT_MERGE_SCHEMA, 777);

            // then
            assertThat(유일한_스팬().getName()).isEqualTo("knowledge_type test-model-id");
        }

        @Test
        void converse_성공_시_gen_ai_토큰_사용량_태그를_스팬에_기록한다() {
            // given
            converse가_응답하도록(정상_응답(퀴즈_JSON(1), TokenUsage.builder()
                    .inputTokens(18734).outputTokens(1592).totalTokens(20326).build()));

            // when
            llmClient.generateQuizCommands("test-model-id", QuizSourceDocument.withoutImages("https://bucket/doc.pdf"), "");

            // then
            SpanData span = 유일한_스팬();
            // 스팬 이름은 "<용도(응답 스키마 이름, 없으면 호출 종류)> <모델>" — 한 단계 안의 여러 호출(분류·개념 추출 등)이 관측 화면 트리에서 구분되게
            assertThat(span.getName()).isEqualTo("quizzes test-model-id");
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
            llmClient.generateQuizCommands("test-model-id", QuizSourceDocument.withoutImages("https://bucket/doc.pdf"), "");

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
            llmClient.generateQuizCommands("test-model-id", QuizSourceDocument.withoutImages(presignedUrl), "");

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
            llmClient.generateQuizCommands("test-model-id", QuizSourceDocument.withoutImages("https://bucket/doc.pdf"), "");

            // then
            SpanData span = 유일한_스팬();
            assertThat(span.getAttributes().get(AttributeKey.longKey("langsmith.metadata.quiz_count")))
                    .isEqualTo(2L);
            assertThat(span.getAttributes().get(AttributeKey.longKey("langsmith.metadata.quiz_dropped_count")))
                    .isEqualTo(1L);
        }

        @Test
        void 이미지_개수와_각_이미지의_MB_크기와_축소_여부를_스팬에_기록한다() {
            // given — OTHER(미첨부)도 개수·크기·축소 통계에는 포함된다: 페이지가 어떤 이미지 부하를 갖는지가 관심사다
            converse가_응답하도록(정상_응답(퀴즈_JSON(1), 기본_사용량()));
            QuizSourceDocument source = new QuizSourceDocument("https://bucket/doc.md", List.of(
                    new QuizSourceImage("https://s3/0.png", ImageType.PNG, 1_048_576L, 0, true),
                    new QuizSourceImage("https://s3/1.svg", ImageType.OTHER, 524_288L, 1, false),
                    new QuizSourceImage("https://s3/2.jpg", ImageType.JPEG, 3_145_728L, 2, false)));

            // when
            llmClient.generateQuizCommands("test-model-id", source, "");

            // then — 크기(MiB 기준)·축소 여부는 순번 순서대로
            SpanData span = 유일한_스팬();
            assertThat(span.getAttributes().get(AttributeKey.longKey("langsmith.metadata.image_count")))
                    .isEqualTo(3L);
            assertThat(span.getAttributes().get(AttributeKey.doubleArrayKey("langsmith.metadata.image_sizes_mb")))
                    .containsExactly(1.0, 0.5, 3.0);
            assertThat(span.getAttributes().get(AttributeKey.booleanArrayKey("langsmith.metadata.image_downscaled")))
                    .containsExactly(true, false, false);
            assertThat(span.getAttributes().get(AttributeKey.longKey("langsmith.metadata.image_attached_count")))
                    .isEqualTo(2L);
        }

        @Test
        void 이미지가_없으면_개수_0을_기록하고_크기_축소_목록은_남기지_않는다() {
            // given
            converse가_응답하도록(정상_응답(퀴즈_JSON(1), 기본_사용량()));

            // when
            llmClient.generateQuizCommands("test-model-id", QuizSourceDocument.withoutImages("https://bucket/doc.pdf"), "");

            // then
            SpanData span = 유일한_스팬();
            assertThat(span.getAttributes().get(AttributeKey.longKey("langsmith.metadata.image_count")))
                    .isEqualTo(0L);
            assertThat(span.getAttributes().get(AttributeKey.doubleArrayKey("langsmith.metadata.image_sizes_mb")))
                    .isNull();
            assertThat(span.getAttributes().get(AttributeKey.booleanArrayKey("langsmith.metadata.image_downscaled")))
                    .isNull();
        }

        @Test
        void 다운로드_시간과_Bedrock_호출_시간을_스팬에_기록한다() {
            // given
            converse가_응답하도록(정상_응답(퀴즈_JSON(1), 기본_사용량()));

            // when
            llmClient.generateQuizCommands("test-model-id", QuizSourceDocument.withoutImages("https://bucket/doc.pdf"), "");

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
            assertThatThrownBy(() -> llmClient.generateQuizCommands("test-model-id", QuizSourceDocument.withoutImages("https://bucket/doc.pdf"), ""))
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
            assertThatThrownBy(() -> llmClient.generateQuizCommands("test-model-id", QuizSourceDocument.withoutImages("https://bucket/note.md"), ""))
                    .isInstanceOf(EmptyQuizSourceException.class);
            verifyNoInteractions(bedrockClient);
        }

        @Test
        void docx_문서는_포맷을_docx로_기록한다() {
            // given
            when(s3ContentReader.download(anyString())).thenReturn(docxWithParagraphs("본문"));
            converse가_응답하도록(정상_응답(퀴즈_JSON(1), 기본_사용량()));

            // when
            llmClient.generateQuizCommands("test-model-id", QuizSourceDocument.withoutImages("https://bucket/report.docx?X-Amz-Signature=s"), "");

            // then
            assertThat(유일한_스팬().getAttributes().get(AttributeKey.stringKey("langsmith.metadata.document_format")))
                    .isEqualTo("docx");
        }

        @Test
        void doc_문서는_포맷을_doc으로_기록한다() {
            // given: 형식 판정은 URL 확장자로만 한다 — 바이트는 여기서 열지 않는다(빈 문서 판정 제외)
            when(s3ContentReader.download(anyString())).thenReturn(sampleDoc());
            converse가_응답하도록(정상_응답(퀴즈_JSON(1), 기본_사용량()));

            // when
            llmClient.generateQuizCommands("test-model-id", QuizSourceDocument.withoutImages("https://bucket/legacy.doc"), "");

            // then
            assertThat(유일한_스팬().getAttributes().get(AttributeKey.stringKey("langsmith.metadata.document_format")))
                    .isEqualTo("doc");
        }

        @Test
        void 문단이_없는_docx는_빈_문서로_거부한다() {
            // given: docx는 내용이 없어도 XML 골격 때문에 바이트가 있다 — 추출 텍스트로 판정해야 한다
            when(s3ContentReader.download(anyString())).thenReturn(docxWithParagraphs());

            // when & then
            assertThatThrownBy(() -> llmClient.generateQuizCommands("test-model-id", QuizSourceDocument.withoutImages("https://bucket/report.docx"), ""))
                    .isInstanceOf(EmptyQuizSourceException.class);
            verifyNoInteractions(bedrockClient);
        }

        @Test
        void 공백_문단만_있는_docx도_빈_문서로_거부한다() {
            // given
            when(s3ContentReader.download(anyString())).thenReturn(docxWithParagraphs("   ", ""));

            // when & then
            assertThatThrownBy(() -> llmClient.generateQuizCommands("test-model-id", QuizSourceDocument.withoutImages("https://bucket/report.docx"), ""))
                    .isInstanceOf(EmptyQuizSourceException.class);
            verifyNoInteractions(bedrockClient);
        }

        @Test
        void 내용이_있는_docx는_거부하지_않는다() {
            // given
            when(s3ContentReader.download(anyString())).thenReturn(docxWithParagraphs("학습 자료"));
            converse가_응답하도록(정상_응답(퀴즈_JSON(1), 기본_사용량()));

            // when
            List<QuizCommand> commands = llmClient.generateQuizCommands("test-model-id", QuizSourceDocument.withoutImages("https://bucket/report.docx"), "");

            // then
            assertThat(commands).hasSize(1);
        }

        @Test
        void 손상된_docx는_Bedrock을_호출하지_않고_OfficeDocumentParseException을_던진다() {
            // given: 토큰 검사가 먼저 거르지만, 여기까지 오면 Bedrock에 보내지 않고 명시적으로 실패한다
            when(s3ContentReader.download(anyString())).thenReturn(new byte[]{1, 2, 3});

            // when & then
            assertThatThrownBy(() -> llmClient.generateQuizCommands("test-model-id", QuizSourceDocument.withoutImages("https://bucket/report.docx"), ""))
                    .isInstanceOf(OfficeDocumentParseException.class);
            verifyNoInteractions(bedrockClient);
        }

        private static byte[] docxWithParagraphs(String... paragraphs) {
            try (XWPFDocument document = new XWPFDocument()) {
                for (String paragraph : paragraphs) {
                    document.createParagraph().createRun().setText(paragraph);
                }
                java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
                document.write(out);
                return out.toByteArray();
            } catch (java.io.IOException e) {
                throw new java.io.UncheckedIOException("테스트 docx 생성 실패", e);
            }
        }

        private static byte[] sampleDoc() {
            try (java.io.InputStream in = SdkBedrockLlmClientTest.class.getClassLoader()
                    .getResourceAsStream("fixtures/sample.doc")) {
                return java.util.Objects.requireNonNull(in, "픽스처 없음: fixtures/sample.doc").readAllBytes();
            } catch (java.io.IOException e) {
                throw new java.io.UncheckedIOException("픽스처 로드 실패", e);
            }
        }

        @Test
        void 내용이_있는_MD_문서는_거부하지_않는다() {
            // given
            when(s3ContentReader.download(anyString())).thenReturn("# 학습 자료".getBytes());
            converse가_응답하도록(정상_응답(퀴즈_JSON(1), 기본_사용량()));

            // when
            List<QuizCommand> commands = llmClient.generateQuizCommands("test-model-id", QuizSourceDocument.withoutImages("https://bucket/note.md"), "");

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
            assertThatThrownBy(() -> llmClient.generateQuizCommands("test-model-id", QuizSourceDocument.withoutImages("https://bucket/doc.pdf"), ""))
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
                    bedrockClient, promptProvider, s3ContentReader, tracer, LANGSMITH_METADATA,
                    1024, 8192, true, LIMITS, NO_RETRY);
            String json = 퀴즈_JSON(1);
            converse가_응답하도록(정상_응답(json, 기본_사용량()));

            // when
            capturingClient.generateQuizCommands("test-model-id", QuizSourceDocument.withoutImages("https://bucket/doc.pdf"), "");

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
            llmClient.generateQuizCommands("test-model-id", QuizSourceDocument.withoutImages("https://bucket/doc.pdf"), "");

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
                llmClient.generateQuizCommands("test-model-id", QuizSourceDocument.withoutImages("https://bucket/doc.pdf"), "");
            } finally {
                MDC.remove("traceId");
            }

            // then
            SpanData span = 유일한_스팬();
            assertThat(span.getAttributes().get(AttributeKey.stringKey("langsmith.metadata.app_trace_id")))
                    .isEqualTo("0af7651916cd43dd");
        }

        @Test
        void 메타데이터_네임스페이스는_주입된_LlmSpanMetadata를_따른다() {
            // given — Langfuse 접두사를 주입하면 langsmith 키가 아닌 langfuse 키로 내보낸다
            LlmSpanMetadata langfuseMetadata =
                    new LlmSpanMetadata("langfuse.observation.metadata.", Map.of());
            SdkBedrockLlmClient langfuseClient = new SdkBedrockLlmClient(
                    bedrockClient, promptProvider, s3ContentReader, tracer, langfuseMetadata,
                    1024, 8192, false, LIMITS, NO_RETRY);
            converse가_응답하도록(정상_응답(퀴즈_JSON(1), 기본_사용량()));

            // when
            langfuseClient.generateQuizCommands("test-model-id", QuizSourceDocument.withoutImages("https://bucket/doc.pdf"), "");

            // then
            SpanData span = 유일한_스팬();
            assertThat(span.getAttributes().get(
                    AttributeKey.stringKey("langfuse.observation.metadata.document_name")))
                    .isEqualTo("doc.pdf");
            assertThat(span.getAttributes().get(AttributeKey.stringKey("langsmith.metadata.document_name")))
                    .isNull();
            assertThat(span.getAttributes().get(AttributeKey.stringKey("langsmith.metadata.ls_provider")))
                    .isNull();
        }
    }

    @Nested
    class 요약_빈_텍스트_재시도 {

        private final BedrockRuntimeClient bedrockClient = mock(BedrockRuntimeClient.class);
        private final SdkBedrockLlmClient llmClient = new SdkBedrockLlmClient(
                bedrockClient, mock(QuizPromptProvider.class), mock(S3ContentReader.class),
                OpenTelemetry.noop().getTracer("test"), LANGSMITH_METADATA,
                1024, 8192, false, LIMITS, NO_RETRY);

        private static ConverseResponse 텍스트_없는_응답() {
            // 추론 모델이 생각 토큰으로 출력 상한을 전부 소모한 케이스 — 텍스트 블록이 비어 있다
            return ConverseResponse.builder()
                    .output(ConverseOutput.fromMessage(Message.builder()
                            .role(ConversationRole.ASSISTANT)
                            .content(ContentBlock.fromText(""))
                            .build()))
                    .stopReason(StopReason.MAX_TOKENS)
                    .build();
        }

        private static ConverseResponse 텍스트_응답(String text) {
            return ConverseResponse.builder()
                    .output(ConverseOutput.fromMessage(Message.builder()
                            .role(ConversationRole.ASSISTANT)
                            .content(ContentBlock.fromText(text))
                            .build()))
                    .stopReason(StopReason.END_TURN)
                    .build();
        }

        @Test
        void 요약_텍스트가_비면_전역_상한으로_1회_재시도한다() {
            when(bedrockClient.converse(ArgumentMatchers.<Consumer<ConverseRequest.Builder>>any()))
                    .thenReturn(텍스트_없는_응답(), 텍스트_응답("재시도 요약"));

            String summary = llmClient.summarize("test-model", "sys", "user", 1024);

            assertThat(summary).isEqualTo("재시도 요약");
            verify(bedrockClient, org.mockito.Mockito.times(2))
                    .converse(ArgumentMatchers.<Consumer<ConverseRequest.Builder>>any());
        }

        @Test
        void 재시도_후에도_비면_EMPTY_SUMMARY로_실패한다() {
            when(bedrockClient.converse(ArgumentMatchers.<Consumer<ConverseRequest.Builder>>any()))
                    .thenReturn(텍스트_없는_응답(), 텍스트_없는_응답());

            assertThatThrownBy(() -> llmClient.summarize("test-model", "sys", "user", 1024))
                    .isInstanceOf(BedrockApiException.class)
                    .hasMessageContaining("EMPTY_SUMMARY");
        }

        @Test
        void 상한에_잘린_요약은_마지막_완결_줄까지만_남긴다() {
            // 잘린 꼬리(문장 중간)가 임베딩·배분에 들어가지 않게 후처리 — 개조식이라 줄 단위로 자른다
            when(bedrockClient.converse(ArgumentMatchers.<Consumer<ConverseRequest.Builder>>any()))
                    .thenReturn(ConverseResponse.builder()
                            .output(ConverseOutput.fromMessage(Message.builder()
                                    .role(ConversationRole.ASSISTANT)
                                    .content(ContentBlock.fromText("- 개념 A — 설명\n- 개념 B — 잘린 설"))
                                    .build()))
                            .stopReason(StopReason.MAX_TOKENS)
                            .build());

            String summary = llmClient.summarize("test-model", "sys", "user", 8192);

            assertThat(summary).isEqualTo("- 개념 A — 설명");
        }

        @Test
        void 정상_종료_요약은_잘라내지_않는다() {
            when(bedrockClient.converse(ArgumentMatchers.<Consumer<ConverseRequest.Builder>>any()))
                    .thenReturn(텍스트_응답("- 개념 A — 설명\n- 개념 B — 완결 설명"));

            String summary = llmClient.summarize("test-model", "sys", "user", 8192);

            assertThat(summary).isEqualTo("- 개념 A — 설명\n- 개념 B — 완결 설명");
        }

        @Test
        void 이미_전역_상한으로_호출했으면_재시도하지_않는다() {
            when(bedrockClient.converse(ArgumentMatchers.<Consumer<ConverseRequest.Builder>>any()))
                    .thenReturn(텍스트_없는_응답());

            assertThatThrownBy(() -> llmClient.summarize("test-model", "sys", "user", 8192))
                    .isInstanceOf(BedrockApiException.class);
            verify(bedrockClient, org.mockito.Mockito.times(1))
                    .converse(ArgumentMatchers.<Consumer<ConverseRequest.Builder>>any());
        }
    }

    @Nested
    class Bedrock_호출_실패 {

        private final BedrockRuntimeClient bedrockClient = mock(BedrockRuntimeClient.class);
        private final QuizPromptProvider promptProvider = mock(QuizPromptProvider.class);
        private final S3ContentReader s3ContentReader = mock(S3ContentReader.class);
        private final SdkBedrockLlmClient llmClient = new SdkBedrockLlmClient(
                bedrockClient, promptProvider, s3ContentReader,
                OpenTelemetry.noop().getTracer("test"), LANGSMITH_METADATA,
                1024, 8192, false, LIMITS, NO_RETRY);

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
            assertThatThrownBy(() -> llmClient.generateQuizCommands("test-model-id", QuizSourceDocument.withoutImages("https://bucket/doc.pdf"), ""))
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
            assertThatThrownBy(() -> llmClient.generateQuizCommands("test-model-id", QuizSourceDocument.withoutImages("https://bucket/doc.pdf"), ""))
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
            assertThatThrownBy(() -> llmClient.generateQuizCommands("test-model-id", QuizSourceDocument.withoutImages("https://bucket/doc.pdf"), ""))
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
                OpenTelemetry.noop().getTracer("test"), LANGSMITH_METADATA,
                1024, 8192, false, LIMITS, NO_RETRY);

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
            assertThatThrownBy(() -> llmClient.generateQuizCommands("test-model-id", QuizSourceDocument.withoutImages("https://bucket/doc.pdf"), ""))
                    .isInstanceOf(QuizJsonParseException.class)
                    .hasMessageContaining("max_tokens");
        }
    }

    @Nested
    class 이미지_첨부 {

        private final BedrockRuntimeClient bedrockClient = mock(BedrockRuntimeClient.class);
        private final QuizPromptProvider promptProvider = mock(QuizPromptProvider.class);
        private final S3ContentReader s3ContentReader = mock(S3ContentReader.class);
        private final SdkBedrockLlmClient llmClient = new SdkBedrockLlmClient(
                bedrockClient, promptProvider, s3ContentReader,
                OpenTelemetry.noop().getTracer("test"), LANGSMITH_METADATA,
                1024, 8192, false, LIMITS, NO_RETRY);

        private static final String DOC_URL = "https://bucket/doc.md";

        @BeforeEach
        void setUp() {
            when(promptProvider.systemPrompt()).thenReturn("system");
            when(promptProvider.userPrompt(anyString())).thenReturn("user");
            when(bedrockClient.converse(ArgumentMatchers.<Consumer<ConverseRequest.Builder>>any()))
                    .thenReturn(ConverseResponse.builder()
                            .output(ConverseOutput.fromMessage(Message.builder()
                                    .role(ConversationRole.ASSISTANT)
                                    .content(ContentBlock.fromText(
                                            "{\"quizzes\": [{\"question\": \"질문\", \"answer\": \"정답\","
                                                    + " \"choices\": [\"정답\", \"오답A\", \"오답B\", \"오답C\"]}]}"))
                                    .build()))
                            .stopReason(StopReason.END_TURN)
                            .build());
        }

        private static QuizSourceImage image(String url, ImageType type, int order) {
            return new QuizSourceImage(url, type, 10L, order, false);
        }

        @SuppressWarnings("unchecked")
        private List<ContentBlock> converse가_받은_블록들() {
            ArgumentCaptor<Consumer<ConverseRequest.Builder>> captor = ArgumentCaptor.forClass(Consumer.class);
            verify(bedrockClient).converse(captor.capture());
            ConverseRequest.Builder builder = ConverseRequest.builder();
            captor.getValue().accept(builder);
            return builder.build().messages().get(0).content();
        }

        private String 문서_블록_본문(List<ContentBlock> blocks) {
            return blocks.get(0).document().source().bytes().asUtf8String();
        }

        @Test
        void 이미지가_없으면_블록은_문서와_지시문_2개다() {
            // given
            when(s3ContentReader.download(anyString())).thenReturn("# 자료".getBytes());

            // when
            llmClient.generateQuizCommands("test-model-id", QuizSourceDocument.withoutImages(DOC_URL), "");

            // then
            List<ContentBlock> blocks = converse가_받은_블록들();
            assertThat(blocks).hasSize(2);
            assertThat(blocks.get(0).document()).isNotNull();
            assertThat(blocks.get(1).text()).isEqualTo("user");
        }

        @Test
        void 이미지는_문서와_지시문_사이에_순서와_포맷대로_첨부된다() {
            // given
            when(s3ContentReader.download(DOC_URL))
                    .thenReturn("![a](https://s3/img0) ![b](https://s3/img1)".getBytes());
            when(s3ContentReader.download("https://s3/img0")).thenReturn(new byte[]{1});
            when(s3ContentReader.download("https://s3/img1")).thenReturn(new byte[]{2});
            QuizSourceDocument source = new QuizSourceDocument(DOC_URL, List.of(
                    image("https://s3/img0", ImageType.PNG, 0),
                    image("https://s3/img1", ImageType.WEBP, 1)));

            // when
            llmClient.generateQuizCommands("test-model-id", source, "");

            // then — 문서 → 이미지들 → 지시문 순서
            List<ContentBlock> blocks = converse가_받은_블록들();
            assertThat(blocks).hasSize(4);
            assertThat(blocks.get(0).document()).isNotNull();
            assertThat(blocks.get(1).image().format()).isEqualTo(ImageFormat.PNG);
            assertThat(blocks.get(1).image().source().bytes().asByteArray()).containsExactly(1);
            assertThat(blocks.get(2).image().format()).isEqualTo(ImageFormat.WEBP);
            assertThat(blocks.get(2).image().source().bytes().asByteArray()).containsExactly(2);
            assertThat(blocks.get(3).text()).isEqualTo("user");
        }

        @Test
        void 본문의_이미지_링크는_표식으로_치환되어_문서_블록에_실린다() {
            // given — 모델은 문서 안 S3 URL을 열어볼 수 없다: 표식이 본문↔첨부 대응관계를 만든다
            when(s3ContentReader.download(DOC_URL)).thenReturn("앞 ![도표](https://s3/img0) 뒤".getBytes());
            when(s3ContentReader.download("https://s3/img0")).thenReturn(new byte[]{1});
            QuizSourceDocument source = new QuizSourceDocument(DOC_URL,
                    List.of(image("https://s3/img0", ImageType.PNG, 0)));

            // when
            llmClient.generateQuizCommands("test-model-id", source, "");

            // then
            List<ContentBlock> blocks = converse가_받은_블록들();
            assertThat(문서_블록_본문(blocks)).isEqualTo("앞 ![도표][이미지 1] 뒤");
        }

        @Test
        void 상한_초과분은_앞에서부터_절단하고_미첨부_표식을_남긴다() {
            // given — 21장: 앞 20장만 첨부, 21번째는 미첨부 표식 (조용한 절단 금지)
            StringBuilder markdown = new StringBuilder();
            java.util.List<QuizSourceImage> images = new java.util.ArrayList<>();
            for (int i = 0; i < 21; i++) {
                markdown.append("![](https://s3/img").append(i).append(")\n");
                images.add(image("https://s3/img" + i, ImageType.PNG, i));
            }
            when(s3ContentReader.download(anyString())).thenReturn(new byte[]{9});
            when(s3ContentReader.download(DOC_URL)).thenReturn(markdown.toString().getBytes());

            // when
            llmClient.generateQuizCommands("test-model-id", new QuizSourceDocument(DOC_URL, images), "");

            // then — 문서 1 + 이미지 20 + 지시문 1
            List<ContentBlock> blocks = converse가_받은_블록들();
            assertThat(blocks).hasSize(22);
            String document = 문서_블록_본문(blocks);
            assertThat(document).contains("![][이미지 20]");
            assertThat(document).contains("![][이미지 21 · 미첨부]");
        }

        @Test
        void OTHER_형식은_첨부하지_않고_미첨부_표식을_남긴다() {
            // given — SVG 등은 저장은 됐지만 Bedrock이 못 받는다
            when(s3ContentReader.download(DOC_URL))
                    .thenReturn("![a](https://s3/img0) ![b](https://s3/img1)".getBytes());
            when(s3ContentReader.download("https://s3/img0")).thenReturn(new byte[]{1});
            QuizSourceDocument source = new QuizSourceDocument(DOC_URL, List.of(
                    image("https://s3/img0", ImageType.PNG, 0),
                    image("https://s3/img1", ImageType.OTHER, 1)));

            // when
            llmClient.generateQuizCommands("test-model-id", source, "");

            // then
            List<ContentBlock> blocks = converse가_받은_블록들();
            assertThat(blocks).hasSize(3);
            String document = 문서_블록_본문(blocks);
            assertThat(document).contains("![a][이미지 1]");
            assertThat(document).contains("![b][이미지 2 · 미첨부]");
        }

        @Test
        void 우리_S3에서_이미지_다운로드가_실패하면_예외를_전파한다() {
            // given — 우리 저장소 결함은 건너뛸 문제가 아니다
            when(s3ContentReader.download(DOC_URL)).thenReturn("![](https://s3/img0)".getBytes());
            when(s3ContentReader.download("https://s3/img0")).thenThrow(new RuntimeException("S3 다운로드 실패"));
            QuizSourceDocument source = new QuizSourceDocument(DOC_URL,
                    List.of(image("https://s3/img0", ImageType.PNG, 0)));

            // when & then
            assertThatThrownBy(() -> llmClient.generateQuizCommands("test-model-id", source, ""))
                    .isInstanceOf(RuntimeException.class)
                    .hasMessageContaining("S3 다운로드 실패");
        }
    }

    // PDF 전사(DEV-422·DEV-597) — transcribeDocument 전용 계약: 문서 블록 조립·구조화 출력 요청·페이지 조인·폴백·오류 매핑
    @Nested
    class 전사 {

        private static final String DOCUMENT_URL = "https://bucket/study.pdf";

        private final BedrockRuntimeClient bedrockClient = mock(BedrockRuntimeClient.class);
        private final S3ContentReader s3ContentReader = mock(S3ContentReader.class);
        private final InMemorySpanExporter spanExporter = InMemorySpanExporter.create();
        private final Tracer tracer = SdkTracerProvider.builder()
                .addSpanProcessor(SimpleSpanProcessor.create(spanExporter))
                .build()
                .get("test");
        private final SdkBedrockLlmClient llmClient = new SdkBedrockLlmClient(
                bedrockClient, mock(QuizPromptProvider.class), s3ContentReader,
                tracer, LANGSMITH_METADATA, 1024, 8192, false, LIMITS, NO_RETRY);

        @BeforeEach
        void setUp() {
            when(s3ContentReader.download(DOCUMENT_URL)).thenReturn("PDF 바이트".getBytes());
        }

        private void converse가_응답하도록(ConverseResponse response) {
            when(bedrockClient.converse(ArgumentMatchers.<Consumer<ConverseRequest.Builder>>any()))
                    .thenReturn(response);
        }

        private static ConverseResponse 텍스트_응답(String text, StopReason stopReason) {
            return ConverseResponse.builder()
                    .output(ConverseOutput.fromMessage(Message.builder()
                            .role(ConversationRole.ASSISTANT)
                            .content(ContentBlock.fromText(text))
                            .build()))
                    .stopReason(stopReason)
                    .build();
        }

        @SuppressWarnings("unchecked")
        private ConverseRequest 요청_캡처() {
            ArgumentCaptor<Consumer<ConverseRequest.Builder>> captor = ArgumentCaptor.forClass(Consumer.class);
            verify(bedrockClient).converse(captor.capture());
            ConverseRequest.Builder builder = ConverseRequest.builder();
            captor.getValue().accept(builder);
            return builder.build();
        }

        @Test
        void PDF_문서_블록과_사용자_프롬프트를_보내고_모델_시스템_상한을_설정한다() {
            // given
            converse가_응답하도록(텍스트_응답("{\"pages\": [{\"state\": \"SUCCESS\", \"content\": \"전사 결과\"}]}",
                    StopReason.END_TURN));

            // when
            String result = llmClient.transcribeDocument("transcribe-model", DOCUMENT_URL, "system", "user", 2048);

            // then
            assertThat(result).isEqualTo("<<<PAGE>>>\n전사 결과");
            ConverseRequest request = 요청_캡처();
            assertThat(request.modelId()).isEqualTo("transcribe-model");
            assertThat(request.system().get(0).text()).isEqualTo("system");
            assertThat(request.inferenceConfig().maxTokens()).isEqualTo(2048);
            List<ContentBlock> blocks = request.messages().get(0).content();
            assertThat(blocks).hasSize(2);
            assertThat(blocks.get(0).document().format()).isEqualTo(DocumentFormat.PDF);
            assertThat(blocks.get(0).document().name()).isEqualTo("study-material");
            assertThat(blocks.get(1).text()).isEqualTo("user");
        }

        @Test
        void 텍스트_블록이_없으면_빈_문자열을_반환한다() {
            // given
            converse가_응답하도록(ConverseResponse.builder()
                    .output(ConverseOutput.fromMessage(Message.builder()
                            .role(ConversationRole.ASSISTANT)
                            .content(List.of())
                            .build()))
                    .stopReason(StopReason.END_TURN)
                    .build());

            // when
            String result = llmClient.transcribeDocument("transcribe-model", DOCUMENT_URL, "system", "user", 2048);

            // then
            assertThat(result).isEmpty();
        }

        @Test
        void 전사_스키마로_구조화_출력을_요청한다() {
            // given
            converse가_응답하도록(텍스트_응답("{\"pages\": []}", StopReason.END_TURN));

            // when
            llmClient.transcribeDocument("transcribe-model", DOCUMENT_URL, "system", "user", 2048);

            // then
            OutputConfig outputConfig = 요청_캡처().outputConfig();
            assertThat(outputConfig.textFormat().type()).isEqualTo(OutputFormatType.JSON_SCHEMA);
            assertThat(outputConfig.textFormat().structure().jsonSchema().name()).isEqualTo("transcription");
            assertThat(outputConfig.textFormat().structure().jsonSchema().schema())
                    .isEqualTo(LlmSchemas.TRANSCRIPTION_SCHEMA);
        }

        @Test
        void 출력이_상한에_잘려_JSON이_깨지면_content_를_뽑아_잇는다() {
            // given — 마지막 페이지가 중간에 잘린 응답
            converse가_응답하도록(텍스트_응답(
                    "{\"pages\": [{\"state\": \"SUCCESS\", \"content\": \"첫 페이지\"}, "
                            + "{\"state\": \"SUCCESS\", \"content\": \"잘린 페이",
                    StopReason.MAX_TOKENS));

            // when
            String result = llmClient.transcribeDocument("transcribe-model", DOCUMENT_URL, "system", "user", 2048);

            // then
            assertThat(result).isEqualTo("<<<PAGE>>>\n첫 페이지\n\n<<<PAGE>>>\n잘린 페이");
        }

        @Test
        void 페이지_상태별_개수와_폴백_여부를_스팬에_남긴다() {
            // given
            converse가_응답하도록(텍스트_응답("""
                    {"pages": [
                      {"state": "SUCCESS", "content": "본문"},
                      {"state": "UNREADABLE", "content": ""},
                      {"state": "NO_CONTENT", "content": ""},
                      {"state": "SUCCESS", "content": " "},
                      {"state": "DONE", "content": "x"}
                    ]}
                    """, StopReason.END_TURN));

            // when
            llmClient.transcribeDocument("transcribe-model", DOCUMENT_URL, "system", "user", 2048);

            // then
            List<SpanData> spans = spanExporter.getFinishedSpanItems();
            assertThat(spans).hasSize(1);
            Attributes attributes = spans.get(0).getAttributes();
            assertThat(attributes.get(AttributeKey.longKey("langsmith.metadata.transcribe_page_count"))).isEqualTo(5L);
            assertThat(attributes.get(AttributeKey.longKey("langsmith.metadata.transcribe_unreadable_count")))
                    .isEqualTo(1L);
            assertThat(attributes.get(AttributeKey.longKey("langsmith.metadata.transcribe_no_content_count")))
                    .isEqualTo(1L);
            assertThat(attributes.get(AttributeKey.longKey("langsmith.metadata.transcribe_empty_success_count")))
                    .isEqualTo(1L);
            assertThat(attributes.get(AttributeKey.longKey("langsmith.metadata.transcribe_invalid_count")))
                    .isEqualTo(1L);
            assertThat(attributes.get(AttributeKey.stringKey("langsmith.metadata.transcribe_fallback")))
                    .isEqualTo("false");
        }

        @Test
        void converse가_AwsServiceException을_던지면_에러코드를_담아_BedrockApiException으로_감싼다() {
            // given
            ValidationException aws = ValidationException.builder()
                    .message("The provided model identifier is invalid.")
                    .statusCode(400)
                    .awsErrorDetails(AwsErrorDetails.builder()
                            .errorCode("ValidationException")
                            .errorMessage("The provided model identifier is invalid.")
                            .build())
                    .build();
            when(bedrockClient.converse(ArgumentMatchers.<Consumer<ConverseRequest.Builder>>any()))
                    .thenThrow(aws);

            // when & then
            assertThatThrownBy(() -> llmClient.transcribeDocument(
                    "transcribe-model", DOCUMENT_URL, "system", "user", 2048))
                    .isInstanceOf(BedrockApiException.class)
                    .hasMessageContaining("ValidationException")
                    .hasMessageContaining("400")
                    .hasCause(aws);
        }

        @Test
        void converse가_SdkClientException을_던지면_연결_오류_BedrockApiException으로_감싼다() {
            // given
            SdkClientException network = SdkClientException.create("Unable to execute HTTP request");
            when(bedrockClient.converse(ArgumentMatchers.<Consumer<ConverseRequest.Builder>>any()))
                    .thenThrow(network);

            // when & then
            assertThatThrownBy(() -> llmClient.transcribeDocument(
                    "transcribe-model", DOCUMENT_URL, "system", "user", 2048))
                    .isInstanceOf(BedrockApiException.class)
                    .hasMessageContaining("Bedrock 연결 오류")
                    .hasCause(network);
        }
    }
}
