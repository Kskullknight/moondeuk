package kr.moondeuk.api.review.generation.infrastructure.ai;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import kr.moondeuk.api.review.generation.exception.BedrockApiException;
import kr.moondeuk.api.review.generation.exception.OpenAiApiException;
import kr.moondeuk.api.review.generation.exception.OpenRouterApiException;
import kr.moondeuk.api.review.generation.exception.QuizJsonParseException;
import kr.moondeuk.api.review.quiz.exception.NoValidQuizException;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.ResourceAccessException;
import software.amazon.awssdk.core.exception.SdkClientException;
import software.amazon.awssdk.services.bedrockruntime.model.BedrockRuntimeException;
import software.amazon.awssdk.services.bedrockruntime.model.ThrottlingException;
import software.amazon.awssdk.services.bedrockruntime.model.ValidationException;

import java.io.IOException;
import java.net.ConnectException;
import java.net.http.HttpTimeoutException;
import java.net.SocketTimeoutException;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

// 생성 호출 재시도(DEV-576 Bedrock, DEV-590 OpenAI 공통) — 일시 오류만, 리프 호출 단위로, 상한 안에서 다시 부른다.
class GenerationRetryTest {

    private final SimpleMeterRegistry meterRegistry = new SimpleMeterRegistry();

    private GenerationRetry retry(int maxRetries) {
        return new GenerationRetry(maxRetries, Duration.ZERO, meterRegistry);
    }

    // 예외 목록을 순서대로 던지고 그 뒤에는 값을 돌려주는 호출 — 시도 횟수를 센다
    private static final class Flaky {
        final AtomicInteger calls = new AtomicInteger();
        final Deque<RuntimeException> failures;

        Flaky(RuntimeException... failures) {
            this.failures = new ArrayDeque<>(List.of(failures));
        }

        String call() {
            calls.incrementAndGet();
            RuntimeException next = failures.poll();
            if (next != null) {
                throw next;
            }
            return "ok";
        }
    }

    private static BedrockApiException throttled() {
        ThrottlingException aws = ThrottlingException.builder().statusCode(429).message("Too many requests").build();
        return new BedrockApiException("ThrottlingException", 429, aws);
    }

    private static BedrockApiException serverError() {
        BedrockRuntimeException aws = (BedrockRuntimeException) BedrockRuntimeException.builder()
                .statusCode(503).message("Service unavailable").build();
        return new BedrockApiException("ServiceUnavailableException", 503, aws);
    }

    private static BedrockApiException connectionReset() {
        return new BedrockApiException(SdkClientException.create("connection reset", new IOException("reset")));
    }

    private static BedrockApiException readTimeout() {
        return new BedrockApiException(
                SdkClientException.create("Read timed out", new SocketTimeoutException("Read timed out")));
    }

    private static BedrockApiException badRequest() {
        ValidationException aws = ValidationException.builder().statusCode(400).message("invalid input").build();
        return new BedrockApiException("ValidationException", 400, aws);
    }

    private static OpenAiApiException openAiThrottled() {
        return new OpenAiApiException("rate_limit_exceeded", 429, null);
    }

    private static OpenAiApiException openAiThrottled(Duration retryAfter) {
        return new OpenAiApiException("rate_limit_exceeded", 429, retryAfter, null);
    }

    private static OpenAiApiException openAiServerError() {
        return new OpenAiApiException("server_error", 503, null);
    }

    // RestClient 가 연결 실패를 ResourceAccessException(원인 ConnectException)으로 감싸고, 클라이언트가 (Throwable) 생성자로 받는다
    private static OpenAiApiException openAiConnectionRefused() {
        return new OpenAiApiException(new ResourceAccessException("I/O error", new ConnectException("refused")));
    }

    // JDK HttpClient 읽기 타임아웃 — HttpTimeoutException 이 원인 체인에 들어온다
    private static OpenAiApiException openAiReadTimeout() {
        return new OpenAiApiException(new ResourceAccessException("I/O error",
                new HttpTimeoutException("request timed out")));
    }

    private static OpenAiApiException openAiBadRequest() {
        return new OpenAiApiException("invalid_request_error", 400, null);
    }

    // OpenRouter(DEV-700) — HTTP 상태로 판정하는 점은 OpenAI 와 같고, 402(크레딧 소진)·404(고정 업스트림에 가용 엔드포인트 없음)는 즉시 실패
    private static OpenRouterApiException openRouterStatus(int status) {
        return new OpenRouterApiException("HTTP_" + status, status, null);
    }

    private static OpenRouterApiException openRouterThrottled(Duration retryAfter) {
        return new OpenRouterApiException("HTTP_429", 429, retryAfter, null);
    }

    private static OpenRouterApiException openRouterConnectionRefused() {
        return new OpenRouterApiException(new ResourceAccessException("I/O error", new ConnectException("refused")));
    }

    private static OpenRouterApiException openRouterReadTimeout() {
        return new OpenRouterApiException(new ResourceAccessException("I/O error",
                new java.net.SocketTimeoutException("Read timed out")));
    }

    private double retried(String reason) {
        return meterRegistry.counter("quiz.generation.retried", "operation", "generate", "reason", reason).count();
    }

    @Test
    void 스로틀_429_는_재시도_후_성공하고_throttle_사유로_계측된다() {
        Flaky flaky = new Flaky(throttled());

        String result = retry(2).run("generate", flaky::call);

        assertThat(result).isEqualTo("ok");
        assertThat(flaky.calls.get()).isEqualTo(2);
        assertThat(retried("throttle")).isEqualTo(1);
    }

    @Test
    void 서버_5xx_는_재시도한다() {
        Flaky flaky = new Flaky(serverError());

        assertThat(retry(2).run("generate", flaky::call)).isEqualTo("ok");
        assertThat(flaky.calls.get()).isEqualTo(2);
        assertThat(retried("server_error")).isEqualTo(1);
    }

    @Test
    void 연결_끊김은_재시도한다() {
        Flaky flaky = new Flaky(connectionReset());

        assertThat(retry(2).run("generate", flaky::call)).isEqualTo("ok");
        assertThat(flaky.calls.get()).isEqualTo(2);
        assertThat(retried("client_error")).isEqualTo(1);
    }

    @Test
    void 입력_거부_400_은_재시도_없이_즉시_실패한다() {
        BedrockApiException failure = badRequest();
        Flaky flaky = new Flaky(failure);

        assertThatThrownBy(() -> retry(2).run("generate", flaky::call)).isSameAs(failure);
        assertThat(flaky.calls.get()).isEqualTo(1);
    }

    @Test
    void 읽기_타임아웃은_재시도하지_않는다() {
        BedrockApiException failure = readTimeout();
        Flaky flaky = new Flaky(failure);

        assertThatThrownBy(() -> retry(2).run("generate", flaky::call)).isSameAs(failure);
        assertThat(flaky.calls.get()).isEqualTo(1);
    }

    @Test
    void 응답_JSON_파싱_실패는_다른_일시_오류와_같은_상한까지_재시도한다() {
        Flaky flaky = new Flaky(new QuizJsonParseException("end_turn", new IOException("bad json")),
                new QuizJsonParseException("end_turn", new IOException("bad json")));

        assertThat(retry(2).run("generate", flaky::call)).isEqualTo("ok");
        assertThat(flaky.calls.get()).isEqualTo(3);
        assertThat(retried("json_parse")).isEqualTo(2);
    }

    @Test
    void 응답_JSON_파싱_실패도_상한을_소진하면_마지막_예외를_던진다() {
        QuizJsonParseException last = new QuizJsonParseException("end_turn", new IOException("bad json"));
        Flaky flaky = new Flaky(new QuizJsonParseException("end_turn", new IOException("bad json")),
                new QuizJsonParseException("end_turn", new IOException("bad json")), last);

        assertThatThrownBy(() -> retry(2).run("generate", flaky::call)).isSameAs(last);
        assertThat(flaky.calls.get()).isEqualTo(3);
    }

    @Test
    void 출력_상한에_잘린_파싱_실패는_재시도하지_않는다() {
        QuizJsonParseException failure = new QuizJsonParseException("max_tokens", new IOException("truncated"));
        Flaky flaky = new Flaky(failure);

        assertThatThrownBy(() -> retry(2).run("generate", flaky::call)).isSameAs(failure);
        assertThat(flaky.calls.get()).isEqualTo(1);
    }

    @Test
    void 재시도를_소진하면_마지막_예외를_그대로_던진다() {
        BedrockApiException last = throttled();
        Flaky flaky = new Flaky(throttled(), throttled(), last);

        assertThatThrownBy(() -> retry(2).run("generate", flaky::call)).isSameAs(last);
        assertThat(flaky.calls.get()).isEqualTo(3);
        assertThat(retried("throttle")).isEqualTo(2);
    }

    @Test
    void 최대_재시도_0_이면_비활성이다() {
        BedrockApiException failure = throttled();
        Flaky flaky = new Flaky(failure);

        assertThatThrownBy(() -> retry(0).run("generate", flaky::call)).isSameAs(failure);
        assertThat(flaky.calls.get()).isEqualTo(1);
    }

    @Test
    void 재시도_대상이_아닌_도메인_예외는_그대로_던진다() {
        NoValidQuizException failure = new NoValidQuizException();
        Flaky flaky = new Flaky(failure);

        assertThatThrownBy(() -> retry(2).run("generate", flaky::call)).isSameAs(failure);
        assertThat(flaky.calls.get()).isEqualTo(1);
    }

    @Test
    void 음수_재시도_횟수는_기동을_거부한다() {
        assertThatThrownBy(() -> new GenerationRetry(-1, Duration.ZERO, meterRegistry))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void OpenAI_429_는_재시도_후_성공하고_throttle_사유로_계측된다() {
        Flaky flaky = new Flaky(openAiThrottled());

        assertThat(retry(2).run("generate", flaky::call)).isEqualTo("ok");
        assertThat(flaky.calls.get()).isEqualTo(2);
        assertThat(retried("throttle")).isEqualTo(1);
    }

    @Test
    void OpenAI_5xx_는_server_error_사유로_재시도한다() {
        Flaky flaky = new Flaky(openAiServerError());

        assertThat(retry(2).run("generate", flaky::call)).isEqualTo("ok");
        assertThat(flaky.calls.get()).isEqualTo(2);
        assertThat(retried("server_error")).isEqualTo(1);
    }

    @Test
    void OpenAI_연결_거부는_client_error_사유로_재시도한다() {
        Flaky flaky = new Flaky(openAiConnectionRefused());

        assertThat(retry(2).run("generate", flaky::call)).isEqualTo("ok");
        assertThat(flaky.calls.get()).isEqualTo(2);
        assertThat(retried("client_error")).isEqualTo(1);
    }

    @Test
    void OpenAI_타임아웃은_재시도하지_않는다() {
        OpenAiApiException failure = openAiReadTimeout();
        Flaky flaky = new Flaky(failure);

        assertThatThrownBy(() -> retry(2).run("generate", flaky::call)).isSameAs(failure);
        assertThat(flaky.calls.get()).isEqualTo(1);
    }

    @Test
    void OpenAI_400_은_즉시_실패한다() {
        OpenAiApiException failure = openAiBadRequest();
        Flaky flaky = new Flaky(failure);

        assertThatThrownBy(() -> retry(2).run("generate", flaky::call)).isSameAs(failure);
        assertThat(flaky.calls.get()).isEqualTo(1);
    }

    @Test
    void OpenRouter_429_는_재시도_후_성공하고_throttle_사유로_계측된다() {
        // given
        Flaky flaky = new Flaky(openRouterStatus(429));

        // when & then
        assertThat(retry(2).run("generate", flaky::call)).isEqualTo("ok");
        assertThat(flaky.calls.get()).isEqualTo(2);
        assertThat(retried("throttle")).isEqualTo(1);
    }

    @Test
    void OpenRouter_5xx_와_업스트림_오류_502_524_529_는_server_error_사유로_재시도한다() {
        // given — 502/529 는 업스트림(공급자) 오류, 524 는 OpenRouter 쪽 타임아웃 상태 코드
        for (int status : new int[]{500, 502, 503, 524, 529}) {
            Flaky flaky = new Flaky(openRouterStatus(status));

            // when & then
            assertThat(retry(2).run("generate", flaky::call)).as("HTTP " + status).isEqualTo("ok");
            assertThat(flaky.calls.get()).as("HTTP " + status).isEqualTo(2);
        }
        assertThat(retried("server_error")).isEqualTo(5);
    }

    @Test
    void OpenRouter_연결_거부는_client_error_사유로_재시도한다() {
        // given
        Flaky flaky = new Flaky(openRouterConnectionRefused());

        // when & then
        assertThat(retry(2).run("generate", flaky::call)).isEqualTo("ok");
        assertThat(flaky.calls.get()).isEqualTo(2);
        assertThat(retried("client_error")).isEqualTo(1);
    }

    @Test
    void OpenRouter_크레딧_소진_402_와_가용_엔드포인트_없음_404_는_즉시_실패한다() {
        // given — 다시 불러도 같은 결과(크레딧·고정 업스트림 설정 문제)라 과금 위험만 있다
        for (int status : new int[]{402, 404, 400}) {
            OpenRouterApiException failure = openRouterStatus(status);
            Flaky flaky = new Flaky(failure);

            // when & then
            assertThatThrownBy(() -> retry(2).run("generate", flaky::call)).as("HTTP " + status).isSameAs(failure);
            assertThat(flaky.calls.get()).as("HTTP " + status).isEqualTo(1);
        }
    }

    @Test
    void OpenRouter_읽기_타임아웃은_재시도하지_않는다() {
        // given
        OpenRouterApiException failure = openRouterReadTimeout();
        Flaky flaky = new Flaky(failure);

        // when & then
        assertThatThrownBy(() -> retry(2).run("generate", flaky::call)).isSameAs(failure);
        assertThat(flaky.calls.get()).isEqualTo(1);
    }

    @Test
    void OpenRouter_429_의_Retry_After_가_백오프보다_길면_그만큼_기다린다() {
        // given
        GenerationRetry retry = new GenerationRetry(2, Duration.ofMillis(10), meterRegistry);

        // when
        Duration wait = retry.waitBefore(openRouterThrottled(Duration.ofSeconds(3)), 1);

        // then
        assertThat(wait).isEqualTo(Duration.ofSeconds(3));
    }

    @Test
    void OpenAI_절단_파싱_실패는_재시도하지_않는다() {
        // OpenAI 의 절단 사유는 "max_output_tokens" — Bedrock 의 "max_tokens" 부분 문자열 판정만으로는 걸러지지 않았다
        QuizJsonParseException failure = new QuizJsonParseException("max_output_tokens", new IOException("truncated"));
        Flaky flaky = new Flaky(failure);

        assertThatThrownBy(() -> retry(2).run("generate", flaky::call)).isSameAs(failure);
        assertThat(flaky.calls.get()).isEqualTo(1);
    }

    // --- Retry-After (DEV-610) ---

    @Test
    void OpenAI_429_의_Retry_After_가_백오프보다_길면_그만큼_기다린다() {
        GenerationRetry retry = new GenerationRetry(2, Duration.ZERO, meterRegistry);

        assertThat(retry.waitBefore(openAiThrottled(Duration.ofSeconds(7)), 1)).isEqualTo(Duration.ofSeconds(7));
    }

    @Test
    void Retry_After_가_백오프보다_짧으면_백오프를_쓴다() {
        GenerationRetry retry = new GenerationRetry(2, Duration.ofSeconds(4), meterRegistry);

        // 백오프 1회차 = 4s + 지터(0~2s) ≥ 4s > Retry-After 1s
        assertThat(retry.waitBefore(openAiThrottled(Duration.ofSeconds(1)), 1))
                .isGreaterThanOrEqualTo(Duration.ofSeconds(4));
    }

    @Test
    void Retry_After_는_상한까지만_따른다() {
        GenerationRetry retry = new GenerationRetry(2, Duration.ZERO, meterRegistry);

        assertThat(retry.waitBefore(openAiThrottled(Duration.ofMinutes(10)), 1))
                .isEqualTo(GenerationRetry.MAX_RETRY_AFTER);
    }

    @Test
    void Retry_After_가_없거나_Bedrock_스로틀이면_백오프만_쓴다() {
        GenerationRetry retry = new GenerationRetry(2, Duration.ZERO, meterRegistry);

        assertThat(retry.waitBefore(openAiThrottled(), 1)).isEqualTo(Duration.ZERO);
        assertThat(retry.waitBefore(throttled(), 1)).isEqualTo(Duration.ZERO);
    }

    @Test
    void Retry_After_를_실은_429_도_throttle_사유로_재시도된다() {
        Flaky flaky = new Flaky(openAiThrottled(Duration.ofMillis(10)));

        String result = retry(2).run("generate", flaky::call);

        assertThat(result).isEqualTo("ok");
        assertThat(flaky.calls.get()).isEqualTo(2);
        assertThat(retried("throttle")).isEqualTo(1);
    }
}
