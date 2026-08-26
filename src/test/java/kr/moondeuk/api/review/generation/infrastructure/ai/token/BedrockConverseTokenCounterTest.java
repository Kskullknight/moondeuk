package kr.moondeuk.api.review.generation.infrastructure.ai.token;

import kr.moondeuk.api.review.generation.exception.TokenCountException;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import software.amazon.awssdk.core.SdkBytes;
import software.amazon.awssdk.core.exception.SdkClientException;
import software.amazon.awssdk.services.bedrockruntime.BedrockRuntimeClient;
import software.amazon.awssdk.services.bedrockruntime.model.AccessDeniedException;
import software.amazon.awssdk.services.bedrockruntime.model.ContentBlock;
import software.amazon.awssdk.services.bedrockruntime.model.ConversationRole;
import software.amazon.awssdk.services.bedrockruntime.model.ConverseTokensRequest;
import software.amazon.awssdk.services.bedrockruntime.model.CountTokensRequest;
import software.amazon.awssdk.services.bedrockruntime.model.CountTokensResponse;
import software.amazon.awssdk.services.bedrockruntime.model.DocumentBlock;
import software.amazon.awssdk.services.bedrockruntime.model.DocumentFormat;
import software.amazon.awssdk.services.bedrockruntime.model.DocumentSource;
import software.amazon.awssdk.services.bedrockruntime.model.ImageBlock;
import software.amazon.awssdk.services.bedrockruntime.model.ImageFormat;
import software.amazon.awssdk.services.bedrockruntime.model.ImageSource;
import software.amazon.awssdk.services.bedrockruntime.model.Message;
import software.amazon.awssdk.services.bedrockruntime.model.ResourceNotFoundException;
import software.amazon.awssdk.services.bedrockruntime.model.S3Location;
import software.amazon.awssdk.services.bedrockruntime.model.SystemContentBlock;
import software.amazon.awssdk.services.bedrockruntime.model.ValidationException;

import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class BedrockConverseTokenCounterTest {

    private static final String MODEL_ID = "us.anthropic.claude-sonnet-4-6";

    private final BedrockRuntimeClient bedrockClient = mock(BedrockRuntimeClient.class);
    private final BedrockConverseTokenCounter counter = new BedrockConverseTokenCounter(bedrockClient);

    private static ConverseTokensRequest sampleRequest() {
        return ConverseTokensRequest.builder()
                .system(SystemContentBlock.fromText("너는 퀴즈 출제자다."))
                .messages(Message.builder()
                        .role(ConversationRole.USER)
                        .content(ContentBlock.fromText("이 문서로 퀴즈를 만들어줘."))
                        .build())
                .build();
    }

    @Nested
    class 정상_계산 {

        @Test
        void 요청을_그대로_전달하고_응답_토큰_수를_반환한다() {
            // given
            ConverseTokensRequest request = sampleRequest();
            when(bedrockClient.countTokens(any(CountTokensRequest.class)))
                    .thenReturn(CountTokensResponse.builder().inputTokens(42).build());

            // when
            TokenCountResult result = counter.count(MODEL_ID, request);

            // then - CountTokens 응답은 텍스트 토큰으로 구분된다
            assertThat(result.textTokens()).isEqualTo(42);
            assertThat(result.imageTokens()).isZero();
            ArgumentCaptor<CountTokensRequest> captor = ArgumentCaptor.forClass(CountTokensRequest.class);
            verify(bedrockClient).countTokens(captor.capture());
            assertThat(captor.getValue().input().converse()).isEqualTo(request);
        }
    }

    @Nested
    class 모델_ID_변환 {

        // CountTokens는 크로스리전 inference profile ID를 거부한다
        // ("The provided model doesn't support counting tokens." — us-east-1 실측, 2026-08-26).
        // 토큰 수는 라우팅 리전과 무관하므로 지역 접두사를 벗긴 기반 모델 ID로 호출해야 한다.
        private String sentModelId(String modelId) {
            return sentModelId(new Fixture(bedrockClient, counter), modelId);
        }

        private Fixture freshCounter() {
            BedrockRuntimeClient client = mock(BedrockRuntimeClient.class);
            return new Fixture(client, new BedrockConverseTokenCounter(client));
        }

        private String sentModelId(Fixture fixture, String modelId) {
            when(fixture.client().countTokens(any(CountTokensRequest.class)))
                    .thenReturn(CountTokensResponse.builder().inputTokens(1).build());
            fixture.counter().count(modelId, sampleRequest());
            ArgumentCaptor<CountTokensRequest> captor = ArgumentCaptor.forClass(CountTokensRequest.class);
            verify(fixture.client()).countTokens(captor.capture());
            return captor.getValue().modelId();
        }

        record Fixture(BedrockRuntimeClient client, BedrockConverseTokenCounter counter) {
        }

        @Test
        void 크로스리전_프로필_접두사를_벗겨_기반_모델_ID로_호출한다() {
            // when & then
            assertThat(sentModelId("us.anthropic.claude-sonnet-4-6"))
                    .isEqualTo("anthropic.claude-sonnet-4-6");
        }

        @Test
        void eu_apac_global_접두사도_벗긴다() {
            // when & then
            assertThat(sentModelId(freshCounter(), "eu.amazon.nova-lite-v1:0"))
                    .isEqualTo("amazon.nova-lite-v1:0");
            assertThat(sentModelId(freshCounter(), "apac.anthropic.claude-sonnet-4-6"))
                    .isEqualTo("anthropic.claude-sonnet-4-6");
            assertThat(sentModelId(freshCounter(), "global.anthropic.claude-sonnet-4-6"))
                    .isEqualTo("anthropic.claude-sonnet-4-6");
        }

        @Test
        void 접두사가_없는_기반_모델_ID는_그대로_호출한다() {
            // when & then
            assertThat(sentModelId("anthropic.claude-sonnet-4-6"))
                    .isEqualTo("anthropic.claude-sonnet-4-6");
        }

        @Test
        void 알려진_지역_접두사가_아니면_변경하지_않는다() {
            // when & then - openai. 같은 제공자 접두사를 오인해 벗기면 안 된다
            assertThat(sentModelId("openai.gpt-oss-120b-1:0"))
                    .isEqualTo("openai.gpt-oss-120b-1:0");
        }

    }

    @Nested
    class 인자_검증 {

        @Test
        void 모델_ID가_없으면_거부한다() {
            // when & then
            assertThatIllegalArgumentException()
                    .isThrownBy(() -> counter.count(" ", sampleRequest()));
            assertThatIllegalArgumentException()
                    .isThrownBy(() -> counter.count(null, sampleRequest()));
            verifyNoInteractions(bedrockClient);
        }

        @Test
        void 입력이_null이면_거부한다() {
            // when & then
            assertThatIllegalArgumentException()
                    .isThrownBy(() -> counter.count(MODEL_ID, null));
            verifyNoInteractions(bedrockClient);
        }
    }

    @Nested
    class 비정상_응답 {

        @Test
        void 토큰_수가_없는_응답은_provider_실패로_변환한다() {
            // given
            when(bedrockClient.countTokens(any(CountTokensRequest.class)))
                    .thenReturn(CountTokensResponse.builder().build());

            // when & then
            assertThatExceptionOfType(TokenCountException.class)
                    .isThrownBy(() -> counter.count(MODEL_ID, sampleRequest()))
                    .satisfies(e -> assertThat(e.failureType())
                            .isEqualTo(TokenCountException.FailureType.PROVIDER_FAILURE));
        }

        @Test
        void 음수_토큰_수_응답은_provider_실패로_변환한다() {
            // given
            when(bedrockClient.countTokens(any(CountTokensRequest.class)))
                    .thenReturn(CountTokensResponse.builder().inputTokens(-1).build());

            // when & then
            assertThatExceptionOfType(TokenCountException.class)
                    .isThrownBy(() -> counter.count(MODEL_ID, sampleRequest()))
                    .satisfies(e -> assertThat(e.failureType())
                            .isEqualTo(TokenCountException.FailureType.PROVIDER_FAILURE));
        }
    }

    @Nested
    class 호출_실패_변환 {

        @Test
        void 검증_오류는_미지원_모델_또는_입력으로_변환한다() {
            // given
            ValidationException cause = (ValidationException) ValidationException.builder()
                    .message("model does not support CountTokens").build();
            when(bedrockClient.countTokens(any(CountTokensRequest.class))).thenThrow(cause);

            // when & then
            assertThatExceptionOfType(TokenCountException.class)
                    .isThrownBy(() -> counter.count(MODEL_ID, sampleRequest()))
                    .satisfies(e -> {
                        assertThat(e.failureType())
                                .isEqualTo(TokenCountException.FailureType.UNSUPPORTED_MODEL_OR_INPUT);
                        assertThat(e.getCause()).isSameAs(cause);
                    });
        }

        @Test
        void 모델_미존재_오류는_미지원_모델_또는_입력으로_변환한다() {
            // given
            ResourceNotFoundException cause = (ResourceNotFoundException) ResourceNotFoundException.builder()
                    .message("model not found").build();
            when(bedrockClient.countTokens(any(CountTokensRequest.class))).thenThrow(cause);

            // when & then
            assertThatExceptionOfType(TokenCountException.class)
                    .isThrownBy(() -> counter.count(MODEL_ID, sampleRequest()))
                    .satisfies(e -> assertThat(e.failureType())
                            .isEqualTo(TokenCountException.FailureType.UNSUPPORTED_MODEL_OR_INPUT));
        }

        @Test
        void 권한_오류는_provider_실패로_변환한다() {
            // given
            AccessDeniedException cause = (AccessDeniedException) AccessDeniedException.builder()
                    .message("not authorized to perform bedrock:CountTokens").build();
            when(bedrockClient.countTokens(any(CountTokensRequest.class))).thenThrow(cause);

            // when & then
            assertThatExceptionOfType(TokenCountException.class)
                    .isThrownBy(() -> counter.count(MODEL_ID, sampleRequest()))
                    .satisfies(e -> assertThat(e.failureType())
                            .isEqualTo(TokenCountException.FailureType.PROVIDER_FAILURE));
        }

        @Test
        void 네트워크_오류는_provider_실패로_변환하고_재시도하지_않는다() {
            // given
            SdkClientException cause = SdkClientException.create("connection reset");
            when(bedrockClient.countTokens(any(CountTokensRequest.class))).thenThrow(cause);

            // when & then
            assertThatExceptionOfType(TokenCountException.class)
                    .isThrownBy(() -> counter.count(MODEL_ID, sampleRequest()))
                    .satisfies(e -> {
                        assertThat(e.failureType())
                                .isEqualTo(TokenCountException.FailureType.PROVIDER_FAILURE);
                        assertThat(e.getCause()).isSameAs(cause);
                    });
            verify(bedrockClient, times(1)).countTokens(any(CountTokensRequest.class));
        }

        @Test
        void 사용자_노출_메시지에_AWS_상세_메시지를_담지_않는다() {
            // given
            ValidationException cause = (ValidationException) ValidationException.builder()
                    .message("internal aws detail abc-123").build();
            when(bedrockClient.countTokens(any(CountTokensRequest.class))).thenThrow(cause);

            // when & then
            assertThatExceptionOfType(TokenCountException.class)
                    .isThrownBy(() -> counter.count(MODEL_ID, sampleRequest()))
                    .satisfies(e -> assertThat(e.getMessage()).doesNotContain("abc-123"));
        }
    }

    @Nested
    class 하이브리드_변환 {

        // CountTokens는 document·image 블록을 받지 못한다("Document input not supported for token
        // counting" — us-east-1 실측, 2026-08-26). 문서는 텍스트로 펼쳐 전달하고(실제 토크나이저 기준),
        // 이미지는 ceil(w×h/750) 로컬 공식으로 합산한다.
        private ConverseTokensRequest sentConverse() {
            ArgumentCaptor<CountTokensRequest> captor = ArgumentCaptor.forClass(CountTokensRequest.class);
            verify(bedrockClient).countTokens(captor.capture());
            return captor.getValue().input().converse();
        }

        private void stubCount(int tokens) {
            when(bedrockClient.countTokens(any(CountTokensRequest.class)))
                    .thenReturn(CountTokensResponse.builder().inputTokens(tokens).build());
        }

        @Test
        void 문서를_이름_컨텍스트_본문_텍스트_블록으로_펼쳐_전달한다() {
            // given
            stubCount(100);
            String markdown = "# 제목\n\n본문입니다.";
            ConverseTokensRequest request = ConverseTokensRequest.builder()
                    .messages(Message.builder()
                            .role(ConversationRole.USER)
                            .content(
                                    ContentBlock.fromDocument(DocumentBlock.builder()
                                            .format(DocumentFormat.MD)
                                            .name("study-material")
                                            .context("3장 강의 자료")
                                            .source(DocumentSource.fromBytes(SdkBytes.fromByteArray(
                                                    markdown.getBytes(StandardCharsets.UTF_8))))
                                            .build()),
                                    ContentBlock.fromText("퀴즈 만들어줘"))
                            .build())
                    .build();

            // when
            TokenCountResult result = counter.count(MODEL_ID, request);

            // then
            assertThat(result.textTokens()).isEqualTo(100);
            assertThat(result.imageTokens()).isZero();
            List<ContentBlock> sent = sentConverse().messages().getFirst().content();
            assertThat(sent).containsExactly(
                    ContentBlock.fromText("study-material"),
                    ContentBlock.fromText("3장 강의 자료"),
                    ContentBlock.fromText(markdown),
                    ContentBlock.fromText("퀴즈 만들어줘"));
        }

        @Test
        void PDF_문서는_추출한_텍스트로_펼친다() {
            // given
            stubCount(5);
            byte[] pdf = TokenCountFixtures.pdfWithPages("Hello world");
            ConverseTokensRequest request = ConverseTokensRequest.builder()
                    .messages(Message.builder()
                            .role(ConversationRole.USER)
                            .content(ContentBlock.fromDocument(DocumentBlock.builder()
                                    .format(DocumentFormat.PDF)
                                    .name("lecture")
                                    .source(DocumentSource.fromBytes(SdkBytes.fromByteArray(pdf)))
                                    .build()))
                            .build())
                    .build();

            // when
            counter.count(MODEL_ID, request);

            // then
            List<ContentBlock> sent = sentConverse().messages().getFirst().content();
            assertThat(sent.getFirst()).isEqualTo(ContentBlock.fromText("lecture"));
            assertThat(sent.get(1).text()).contains("Hello world");
        }

        @Test
        void 이미지는_로컬_공식으로_합산하고_요청에서_제거한다() {
            // given - ceil(200×100 / 750) = 27
            stubCount(10);
            ConverseTokensRequest request = ConverseTokensRequest.builder()
                    .messages(Message.builder()
                            .role(ConversationRole.USER)
                            .content(
                                    ContentBlock.fromImage(ImageBlock.builder()
                                            .format(ImageFormat.PNG)
                                            .source(ImageSource.fromBytes(SdkBytes.fromByteArray(
                                                    TokenCountFixtures.pngBytes(200, 100))))
                                            .build()),
                                    ContentBlock.fromText("이 이미지로 퀴즈 만들어줘"))
                            .build())
                    .build();

            // when
            TokenCountResult result = counter.count(MODEL_ID, request);

            // then - CountTokens 결과는 텍스트, 로컬 공식은 이미지로 구분된다
            assertThat(result.textTokens()).isEqualTo(10);
            assertThat(result.imageTokens()).isEqualTo(27);
            assertThat(result.totalTokens()).isEqualTo(37);
            assertThat(sentConverse().messages().getFirst().content())
                    .containsExactly(ContentBlock.fromText("이 이미지로 퀴즈 만들어줘"));
        }

        @Test
        void 이미지만_있는_요청은_CountTokens_호출_없이_로컬_공식만으로_계산한다() {
            // given
            ConverseTokensRequest request = ConverseTokensRequest.builder()
                    .messages(Message.builder()
                            .role(ConversationRole.USER)
                            .content(ContentBlock.fromImage(ImageBlock.builder()
                                    .format(ImageFormat.PNG)
                                    .source(ImageSource.fromBytes(SdkBytes.fromByteArray(
                                            TokenCountFixtures.pngBytes(200, 100))))
                                    .build()))
                            .build())
                    .build();

            // when
            TokenCountResult result = counter.count(MODEL_ID, request);

            // then
            assertThat(result.textTokens()).isZero();
            assertThat(result.imageTokens()).isEqualTo(27);
            verifyNoInteractions(bedrockClient);
        }

        @Test
        void citations_활성_PDF는_텍스트를_펼치고_페이지_이미지_토큰을_합산한다() {
            // given - Claude 비주얼 모드와 동일: 추출 텍스트는 CountTokens로, 페이지 이미지는
            // 비전 상한(장변 1568px) 가정 ceil(w×h/750)로 — Letter 1쪽 = 2534 토큰
            stubCount(50);
            ConverseTokensRequest request = ConverseTokensRequest.builder()
                    .messages(Message.builder()
                            .role(ConversationRole.USER)
                            .content(ContentBlock.fromDocument(DocumentBlock.builder()
                                    .format(DocumentFormat.PDF)
                                    .name("cited")
                                    .citations(c -> c.enabled(true))
                                    .source(DocumentSource.fromBytes(SdkBytes.fromByteArray(
                                            TokenCountFixtures.pdfWithPages("page"))))
                                    .build()))
                            .build())
                    .build();

            // when
            TokenCountResult result = counter.count(MODEL_ID, request);

            // then
            assertThat(result.textTokens()).isEqualTo(50);
            assertThat(result.imageTokens()).isEqualTo(2534);
            List<ContentBlock> sent = sentConverse().messages().getFirst().content();
            assertThat(sent.getFirst()).isEqualTo(ContentBlock.fromText("cited"));
            assertThat(sent.get(1).text()).contains("page");
        }

        @Test
        void S3_참조_문서는_거부한다() {
            // given - 호출자가 미리 내려받아 인라인 bytes로 전달하는 계약
            ConverseTokensRequest request = ConverseTokensRequest.builder()
                    .messages(Message.builder()
                            .role(ConversationRole.USER)
                            .content(ContentBlock.fromDocument(DocumentBlock.builder()
                                    .format(DocumentFormat.PDF)
                                    .name("remote")
                                    .source(DocumentSource.fromS3Location(S3Location.builder()
                                            .uri("s3://bucket/key.pdf").build()))
                                    .build()))
                            .build())
                    .build();

            // when & then
            assertThatExceptionOfType(TokenCountException.class)
                    .isThrownBy(() -> counter.count(MODEL_ID, request))
                    .satisfies(e -> assertThat(e.failureType())
                            .isEqualTo(TokenCountException.FailureType.UNSUPPORTED_MODEL_OR_INPUT));
            verifyNoInteractions(bedrockClient);
        }
    }
}
