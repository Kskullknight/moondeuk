package kr.moondeuk.api.review.generation.infrastructure.ai.token;

import kr.moondeuk.api.review.generation.exception.TokenCountException;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import software.amazon.awssdk.core.exception.SdkClientException;
import software.amazon.awssdk.services.bedrockruntime.BedrockRuntimeClient;
import software.amazon.awssdk.services.bedrockruntime.model.AccessDeniedException;
import software.amazon.awssdk.services.bedrockruntime.model.ContentBlock;
import software.amazon.awssdk.services.bedrockruntime.model.ConversationRole;
import software.amazon.awssdk.services.bedrockruntime.model.ConverseTokensRequest;
import software.amazon.awssdk.services.bedrockruntime.model.CountTokensRequest;
import software.amazon.awssdk.services.bedrockruntime.model.CountTokensResponse;
import software.amazon.awssdk.services.bedrockruntime.model.Message;
import software.amazon.awssdk.services.bedrockruntime.model.ResourceNotFoundException;
import software.amazon.awssdk.services.bedrockruntime.model.SystemContentBlock;
import software.amazon.awssdk.services.bedrockruntime.model.ValidationException;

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
        void 모델_ID와_요청을_그대로_전달하고_응답_토큰_수를_반환한다() {
            // given
            ConverseTokensRequest request = sampleRequest();
            when(bedrockClient.countTokens(any(CountTokensRequest.class)))
                    .thenReturn(CountTokensResponse.builder().inputTokens(42).build());

            // when
            TokenCountResult result = counter.count(MODEL_ID, request);

            // then
            assertThat(result.inputTokens()).isEqualTo(42);
            ArgumentCaptor<CountTokensRequest> captor = ArgumentCaptor.forClass(CountTokensRequest.class);
            verify(bedrockClient).countTokens(captor.capture());
            assertThat(captor.getValue().modelId()).isEqualTo(MODEL_ID);
            assertThat(captor.getValue().input().converse()).isEqualTo(request);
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
}
