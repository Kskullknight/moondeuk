package kr.moondeuk.api.review.generation.infrastructure.ai.token;

import kr.moondeuk.api.review.generation.exception.TokenCountException;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.apache.http.conn.ConnectTimeoutException;
import org.apache.http.conn.ConnectionPoolTimeoutException;
import org.mockito.ArgumentCaptor;
import software.amazon.awssdk.awscore.exception.AwsServiceException;
import software.amazon.awssdk.core.SdkBytes;
import software.amazon.awssdk.core.exception.ApiCallAttemptTimeoutException;
import software.amazon.awssdk.core.exception.ApiCallTimeoutException;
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
import software.amazon.awssdk.services.bedrockruntime.model.InternalServerException;
import software.amazon.awssdk.services.bedrockruntime.model.Message;
import software.amazon.awssdk.services.bedrockruntime.model.ResourceNotFoundException;
import software.amazon.awssdk.services.bedrockruntime.model.S3Location;
import software.amazon.awssdk.services.bedrockruntime.model.SystemContentBlock;
import software.amazon.awssdk.services.bedrockruntime.model.ThrottlingException;
import software.amazon.awssdk.services.bedrockruntime.model.ValidationException;

import java.io.IOException;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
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

    private static final int MAX_RETRIES = 2; // 최초 1회 + 재시도 2회 = 총 3회 시도

    private final BedrockRuntimeClient bedrockClient = mock(BedrockRuntimeClient.class);
    // 테스트에선 대기 0 — backoff 값 자체는 검증 대상이 아니다
    private final BedrockConverseTokenCounter counter =
            new BedrockConverseTokenCounter(bedrockClient, MAX_RETRIES, Duration.ZERO);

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
            return new Fixture(client, new BedrockConverseTokenCounter(client, MAX_RETRIES, Duration.ZERO));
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
        void 네트워크_오류는_재시도를_다_쓴_뒤_provider_실패로_변환한다() {
            // given - 일시 네트워크 오류는 재시도 대상(DEV-552); 계속 실패하면 마지막 예외를 cause 로 보존한다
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
            verify(bedrockClient, times(1 + MAX_RETRIES)).countTokens(any(CountTokensRequest.class));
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
    class 일시_오류_재시도 {

        // Bedrock 일시 5xx 1회가 곧 유저 1명 생성 거절이 되지 않도록 CountTokens 호출만 재시도한다(DEV-552,
        // prod 2026-09-24 "Try your request again" 500 실측). 공유 클라이언트는 max-attempts=1 이라
        // (생성 호출의 값비싼 자동 재시도 방지) SDK 가 아니라 카운터가 직접 재시도한다.
        private CountTokensResponse ok(int tokens) {
            return CountTokensResponse.builder().inputTokens(tokens).build();
        }

        private AwsServiceException serverError() {
            return InternalServerException.builder()
                    .statusCode(500)
                    .message("The system encountered an unexpected error during processing. Try your request again.")
                    .build();
        }

        private AwsServiceException throttling() {
            return ThrottlingException.builder().statusCode(429).message("Too many requests").build();
        }

        private void assertSingleAttempt(Throwable failure) {
            when(bedrockClient.countTokens(any(CountTokensRequest.class))).thenThrow(failure);
            assertThatExceptionOfType(TokenCountException.class)
                    .isThrownBy(() -> counter.count(MODEL_ID, sampleRequest()));
            verify(bedrockClient, times(1)).countTokens(any(CountTokensRequest.class));
        }

        @Test
        void 서버_오류_1회_뒤_성공하면_정상_결과를_돌려준다() {
            // given
            when(bedrockClient.countTokens(any(CountTokensRequest.class)))
                    .thenThrow(serverError())
                    .thenReturn(ok(42));

            // when
            TokenCountResult result = counter.count(MODEL_ID, sampleRequest());

            // then
            assertThat(result.textTokens()).isEqualTo(42);
            verify(bedrockClient, times(2)).countTokens(any(CountTokensRequest.class));
        }

        @Test
        void 스로틀링_뒤_성공하면_정상_결과를_돌려준다() {
            // given
            when(bedrockClient.countTokens(any(CountTokensRequest.class)))
                    .thenThrow(throttling())
                    .thenReturn(ok(7));

            // when
            TokenCountResult result = counter.count(MODEL_ID, sampleRequest());

            // then
            assertThat(result.textTokens()).isEqualTo(7);
            verify(bedrockClient, times(2)).countTokens(any(CountTokensRequest.class));
        }

        @Test
        void 네트워크_오류_뒤_성공하면_정상_결과를_돌려준다() {
            // given
            when(bedrockClient.countTokens(any(CountTokensRequest.class)))
                    .thenThrow(SdkClientException.create("connection reset", new IOException("Connection reset")))
                    .thenReturn(ok(3));

            // when
            TokenCountResult result = counter.count(MODEL_ID, sampleRequest());

            // then
            assertThat(result.textTokens()).isEqualTo(3);
            verify(bedrockClient, times(2)).countTokens(any(CountTokensRequest.class));
        }

        @Test
        void 재시도를_다_써도_실패하면_시도_횟수를_담아_provider_실패로_변환한다() {
            // given
            AwsServiceException last = serverError();
            when(bedrockClient.countTokens(any(CountTokensRequest.class)))
                    .thenThrow(serverError(), serverError(), last);

            // when & then
            assertThatExceptionOfType(TokenCountException.class)
                    .isThrownBy(() -> counter.count(MODEL_ID, sampleRequest()))
                    .satisfies(e -> {
                        assertThat(e.failureType()).isEqualTo(TokenCountException.FailureType.PROVIDER_FAILURE);
                        assertThat(e.getMessage()).contains("3회 시도");
                        assertThat(e.getCause()).isSameAs(last);
                    });
            verify(bedrockClient, times(3)).countTokens(any(CountTokensRequest.class));
        }

        @Test
        void 검증_오류_400은_재시도하지_않는다() {
            // when & then - 입력 거부는 결정적 실패라 다시 보내도 같다
            assertSingleAttempt(ValidationException.builder().statusCode(400).message("invalid input").build());
        }

        @Test
        void 권한_오류_403은_재시도하지_않는다() {
            // when & then
            assertSingleAttempt(AccessDeniedException.builder().statusCode(403)
                    .message("not authorized to perform bedrock:CountTokens").build());
        }

        @Test
        void 모델_미존재_404는_재시도하지_않는다() {
            // when & then
            assertSingleAttempt(ResourceNotFoundException.builder().statusCode(404).message("model not found").build());
        }

        @Test
        void API_호출_타임아웃은_재시도하지_않는다() {
            // when & then - 3분 타임아웃을 세 번 반복하면 HTTP 스레드를 9분 점유한다
            assertSingleAttempt(ApiCallTimeoutException.create(180_000));
        }

        @Test
        void API_시도_타임아웃은_재시도하지_않는다() {
            // when & then
            assertSingleAttempt(ApiCallAttemptTimeoutException.create(180_000));
        }

        @Test
        void 소켓_read_타임아웃이_원인이면_재시도하지_않는다() {
            // when & then - 응답 바이트가 3분간 없던 경우: 같은 입력이면 같은 결과일 가능성이 크다
            assertSingleAttempt(SdkClientException.create("Read timed out", new SocketTimeoutException("Read timed out")));
        }

        @Test
        void 연결_타임아웃이_원인이면_재시도하지_않는다() {
            // when & then
            assertSingleAttempt(SdkClientException.create("Connect timed out",
                    new ConnectTimeoutException("Connect to bedrock-runtime timed out")));
        }

        @Test
        void 커넥션_풀_대기_타임아웃이_원인이면_재시도하지_않는다() {
            // when & then - 풀이 찬 상태(생성 호출이 연결을 점유)는 200ms 뒤에도 그대로라 2분을 또 기다리게 된다
            assertSingleAttempt(SdkClientException.create("Timeout waiting for connection from pool",
                    new ConnectionPoolTimeoutException("Timeout waiting for connection from pool")));
        }

        @Test
        void 원인이_타임아웃이_아닌_클라이언트_오류는_재시도한다() {
            // given
            when(bedrockClient.countTokens(any(CountTokensRequest.class)))
                    .thenThrow(SdkClientException.create("Unable to execute HTTP request",
                            new IOException("Connection reset by peer")))
                    .thenReturn(ok(1));

            // when
            counter.count(MODEL_ID, sampleRequest());

            // then
            verify(bedrockClient, times(2)).countTokens(any(CountTokensRequest.class));
        }

        @Test
        void 재시도_횟수가_0이면_한_번만_호출한다() {
            // given
            BedrockRuntimeClient client = mock(BedrockRuntimeClient.class);
            BedrockConverseTokenCounter noRetry = new BedrockConverseTokenCounter(client, 0, Duration.ZERO);
            when(client.countTokens(any(CountTokensRequest.class))).thenThrow(serverError());

            // when & then
            assertThatExceptionOfType(TokenCountException.class)
                    .isThrownBy(() -> noRetry.count(MODEL_ID, sampleRequest()))
                    .satisfies(e -> assertThat(e.getMessage()).contains("1회 시도"));
            verify(client, times(1)).countTokens(any(CountTokensRequest.class));
        }
    }

    @Nested
    class 입력_초과_판정 {

        // CountTokens 는 모델 컨텍스트 한도를 넘는 입력을 400 ValidationException 으로 거절한다
        // (prod 2026-09-26·28 실측: "prompt is too long: 2284862 tokens > 1000000 maximum"). 계산조차 거절된
        // 입력은 모델에도 못 넣으므로 미지원 입력이 아니라 상한 초과(INPUT_TOO_LONG)로 구분한다(DEV-552).
        private static final String TOO_LONG = "prompt is too long: 2284862 tokens > 1000000 maximum";

        private ValidationException tooLong(String message) {
            return (ValidationException) ValidationException.builder().message(message).build();
        }

        @Test
        void 너무_길다는_거절은_INPUT_TOO_LONG과_거절_응답의_토큰_수로_변환한다() {
            // given
            ValidationException cause = tooLong(TOO_LONG);
            when(bedrockClient.countTokens(any(CountTokensRequest.class))).thenThrow(cause);

            // when & then
            assertThatExceptionOfType(TokenCountException.class)
                    .isThrownBy(() -> counter.count(MODEL_ID, sampleRequest()))
                    .satisfies(e -> {
                        assertThat(e.failureType()).isEqualTo(TokenCountException.FailureType.INPUT_TOO_LONG);
                        assertThat(e.inputTokens()).isEqualTo(2_284_862);
                        assertThat(e.getCause()).isSameAs(cause);
                    });
        }

        @Test
        void 서비스_상태코드_요청ID가_붙은_실제_메시지_형태도_인식한다() {
            // given - SDK 예외 메시지는 원문 뒤에 서비스·상태 코드·요청 ID 를 덧붙인다
            when(bedrockClient.countTokens(any(CountTokensRequest.class))).thenThrow(tooLong(TOO_LONG
                    + " (Service: BedrockRuntime, Status Code: 400, Request ID: e3d52c48-8c45-4c4a-8049-06f8e33e66a0)"));

            // when & then
            assertThatExceptionOfType(TokenCountException.class)
                    .isThrownBy(() -> counter.count(MODEL_ID, sampleRequest()))
                    .satisfies(e -> {
                        assertThat(e.failureType()).isEqualTo(TokenCountException.FailureType.INPUT_TOO_LONG);
                        assertThat(e.inputTokens()).isEqualTo(2_284_862);
                    });
        }

        @Test
        void PDF가_있으면_거절_응답의_토큰_수에_페이지_이미지_토큰을_합산한다() {
            // given - 정상 경로의 totalTokens(텍스트+이미지)와 같은 뜻이 되도록 로컬 이미지 추정치를 더한다(1쪽 = 1568)
            when(bedrockClient.countTokens(any(CountTokensRequest.class))).thenThrow(tooLong(TOO_LONG));
            ConverseTokensRequest request = ConverseTokensRequest.builder()
                    .messages(Message.builder()
                            .role(ConversationRole.USER)
                            .content(ContentBlock.fromDocument(DocumentBlock.builder()
                                    .format(DocumentFormat.PDF)
                                    .name("lecture")
                                    .source(DocumentSource.fromBytes(SdkBytes.fromByteArray(
                                            TokenCountFixtures.pdfWithPages("page"))))
                                    .build()))
                            .build())
                    .build();

            // when & then
            assertThatExceptionOfType(TokenCountException.class)
                    .isThrownBy(() -> counter.count(MODEL_ID, request))
                    .satisfies(e -> assertThat(e.inputTokens()).isEqualTo(2_284_862 + 1568));
        }

        @Test
        void 합산_토큰_수가_int_범위를_넘으면_미지원_입력으로_거부한다() {
            // given - 거절 응답의 토큰 수 자체가 int 상한이면 이미지 토큰을 더한 값을 담을 수 없다
            when(bedrockClient.countTokens(any(CountTokensRequest.class))).thenThrow(tooLong(
                    "prompt is too long: " + Integer.MAX_VALUE + " tokens > 1000000 maximum"));
            ConverseTokensRequest request = ConverseTokensRequest.builder()
                    .messages(Message.builder()
                            .role(ConversationRole.USER)
                            .content(ContentBlock.fromDocument(DocumentBlock.builder()
                                    .format(DocumentFormat.PDF)
                                    .name("lecture")
                                    .source(DocumentSource.fromBytes(SdkBytes.fromByteArray(
                                            TokenCountFixtures.pdfWithPages("page"))))
                                    .build()))
                            .build())
                    .build();

            // when & then
            assertThatExceptionOfType(TokenCountException.class)
                    .isThrownBy(() -> counter.count(MODEL_ID, request))
                    .satisfies(e -> assertThat(e.failureType())
                            .isEqualTo(TokenCountException.FailureType.UNSUPPORTED_MODEL_OR_INPUT));
        }

        @Test
        void 사용자_노출_메시지에_AWS_원문을_담지_않는다() {
            // given
            when(bedrockClient.countTokens(any(CountTokensRequest.class))).thenThrow(tooLong(TOO_LONG));

            // when & then
            assertThatExceptionOfType(TokenCountException.class)
                    .isThrownBy(() -> counter.count(MODEL_ID, sampleRequest()))
                    .satisfies(e -> assertThat(e.getMessage()).doesNotContain("prompt is too long"));
        }

        @Test
        void 너무_길다는_거절은_재시도하지_않는다() {
            // given - 같은 입력을 다시 보내도 결과가 같은 결정적 실패
            when(bedrockClient.countTokens(any(CountTokensRequest.class))).thenThrow(tooLong(TOO_LONG));

            // when & then
            assertThatExceptionOfType(TokenCountException.class)
                    .isThrownBy(() -> counter.count(MODEL_ID, sampleRequest()));
            verify(bedrockClient, times(1)).countTokens(any(CountTokensRequest.class));
        }
    }

    @Nested
    class 하이브리드_변환 {

        // CountTokens는 document·image 블록을 받지 못한다("Document input not supported for token
        // counting" — us-east-1 실측, 2026-08-26). 문서는 텍스트로 펼쳐 전달하고(실제 토크나이저 기준),
        // 이미지는 28px 패치 수(⌈w/28⌉×⌈h/28⌉, 티어 상한 축소) 로컬 추정으로 합산한다.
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
        void 문서를_이름_본문_텍스트_블록으로_펼쳐_전달한다() {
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
            // given - 200×100 → ⌈200/28⌉ × ⌈100/28⌉ = 32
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
            assertThat(result.imageTokens()).isEqualTo(32);
            assertThat(sentConverse().messages().getFirst().content())
                    .containsExactly(ContentBlock.fromText("이 이미지로 퀴즈 만들어줘"));
        }

        @Test
        void PDF는_텍스트를_펼치고_페이지마다_티어_상한_이미지_토큰을_항상_합산한다() {
            // given - Converse는 옵션과 무관하게 PDF 페이지를 이미지로도 처리한다(2026-08-27 실측 ≈1,568/쪽).
            // 추출 텍스트는 CountTokens로, 페이지 이미지는 표준 티어 상한 1,568을 보수 추정치로 — 1쪽 = 1568
            stubCount(50);
            ConverseTokensRequest request = ConverseTokensRequest.builder()
                    .messages(Message.builder()
                            .role(ConversationRole.USER)
                            .content(ContentBlock.fromDocument(DocumentBlock.builder()
                                    .format(DocumentFormat.PDF)
                                    .name("lecture")
                                    .source(DocumentSource.fromBytes(SdkBytes.fromByteArray(
                                            TokenCountFixtures.pdfWithPages("page"))))
                                    .build()))
                            .build())
                    .build();

            // when
            TokenCountResult result = counter.count(MODEL_ID, request);

            // then
            assertThat(result.textTokens()).isEqualTo(50);
            assertThat(result.imageTokens()).isEqualTo(1568);
            List<ContentBlock> sent = sentConverse().messages().getFirst().content();
            assertThat(sent.getFirst()).isEqualTo(ContentBlock.fromText("lecture"));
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
