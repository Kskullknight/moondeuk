package kr.moondeuk.api.review.generation.infrastructure.ai;

import io.micrometer.core.instrument.MeterRegistry;
import kr.moondeuk.api.review.generation.exception.BedrockApiException;
import kr.moondeuk.api.review.generation.exception.OpenAiApiException;
import kr.moondeuk.api.review.generation.exception.OpenRouterApiException;
import kr.moondeuk.api.review.generation.infrastructure.ai.bedrock.BedrockTransientErrors;
import kr.moondeuk.api.review.generation.exception.QuizJsonParseException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.awscore.exception.AwsServiceException;
import software.amazon.awssdk.core.exception.SdkClientException;

import java.io.InterruptedIOException;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Supplier;

// 생성 계열 LLM 호출(생성·요약·개념 추출·변환)의 일시 오류 재시도 — Bedrock(DEV-576)·OpenAI(DEV-590) 공통.
// 공유 BedrockRuntimeClient 는 max-attempts=1, OpenAI RestClient 도 재시도가 없어 SDK/클라이언트 층은 재시도하지 않는다 — 값비싼 호출을
// 무차별로 두 번 돌리지 않기 위해서다. 대신 여기서 사유를 가려 리프 호출 단위로만 다시 부른다(파일 단위 재시도는 클러스터 하나의 429 에
// 임베딩·요약·생성 전체를 반복하므로 제외).
//  - 스로틀(429)·5xx·연결 오류: maxRetries 까지. 첫 호출이 거절된 것이라 추가 과금 없음. Bedrock 은 원인 AWS 예외로, OpenAI 는 HTTP 상태로 판정.
//    OpenAI 429 가 Retry-After 를 주면 백오프 대신 그만큼 기다린다(DEV-610, MAX_RETRY_AFTER 상한)
//  - 응답 JSON 파싱 실패(출력 절단이 아닌 경우): 같은 상한. 구조화 출력이 어긋난 드문 사건이라 재호출로
//    대개 정상이고, 재과금 비용은 빈도가 낮아 무시할 수준(2026-09-30 결정). 절단(Bedrock max_tokens / OpenAI max_output_tokens)은
//    다시 불러도 같은 길이에서 잘리므로 제외
//  - 타임아웃·400·403·404·도메인 예외: 즉시 실패(BedrockTransientErrors / isOpenAiTimeout)
// 재시도로 살아난 건은 Sentry 에 가지 않으므로 WARN 로그와 quiz.generation.retried 카운터(operation·reason)로 관측한다.
@Slf4j
@Component
public class GenerationRetry {

    static final String METRIC = "quiz.generation.retried";
    // Retry-After 는 이 상한까지만 따른다 — 재시도 대기는 LlmConcurrencyLimiter 퍼밋을 쥔 채 이뤄지므로(호출측이 limiter 안에서
    // 클라이언트를 부른다) 벤더가 아주 긴 값을 주면 생성 전체가 그만큼 멈춘다. 상한을 넘기면 상한만큼만 기다리고 다시 부른다.
    static final Duration MAX_RETRY_AFTER = Duration.ofSeconds(30);

    private final int maxRetries;
    private final Duration delay;
    private final MeterRegistry meterRegistry;

    public GenerationRetry(@Value("${app.ai.generation.max-retries:2}") int maxRetries,
                           @Value("${app.ai.generation.retry-delay:PT1S}") Duration delay,
                           MeterRegistry meterRegistry) {
        if (maxRetries < 0) {
            throw new IllegalArgumentException("generation.max-retries 는 0 이상이어야 합니다: " + maxRetries);
        }
        if (delay.isNegative()) {
            throw new IllegalArgumentException("generation.retry-delay 는 음수일 수 없습니다: " + delay);
        }
        this.maxRetries = maxRetries;
        this.delay = delay;
        this.meterRegistry = meterRegistry;
    }

    // call 은 "converse + 응답 파싱" 한 단위. 준비 단계(S3 다운로드 등)는 밖에 두어 다시 하지 않는다.
    public <T> T run(String operation, Supplier<T> call) {
        return run(operation, call, false);
    }

    // retryTimeouts: 타임아웃도 다시 부른다 — 짧고 싼 호출(임베딩 묶음)용. 생성·전사는 오래 걸린 호출을 통째로 반복하게 돼 쓰지 않는다
    public <T> T run(String operation, Supplier<T> call, boolean retryTimeouts) {
        int retries = 0;
        while (true) {
            try {
                return call.get();
            } catch (RuntimeException e) {
                String reason = retryReason(e);
                if (reason == null && retryTimeouts && isTimeout(e)) {
                    reason = "timeout";
                }
                if (reason == null || retries >= maxRetries) {
                    throw e;
                }
                retries++;
                meterRegistry.counter(METRIC, "operation", operation, "reason", reason).increment();
                Duration wait = waitBefore(e, retries);
                log.warn("LLM {} 재시도 [reason={}, attempt={}/{}, wait={}ms]: {}", operation, reason,
                        retries + 1, maxRetries + 1, wait.toMillis(), e.getMessage());
                sleep(wait);
            }
        }
    }

    // null 이면 재시도하지 않는다. Bedrock 은 원인(AWS 예외)으로, OpenAI 는 HTTP 상태로 판정한다.
    // 큐 워커의 실패 분류(QueueFailures)도 같은 기준으로 "벤더 일시 오류"를 가른다(DEV-705)
    public static String retryReason(RuntimeException e) {
        if (e instanceof QuizJsonParseException) {
            return isTruncated(e.getMessage()) ? null : "json_parse";
        }
        if (e instanceof OpenAiApiException openAi) {
            return openAiReason(openAi);
        }
        if (e instanceof OpenRouterApiException openRouter) {
            return openRouterReason(openRouter);
        }
        if (e instanceof BedrockApiException && e.getCause() != null) {
            return bedrockReason(e.getCause());
        }
        return null;
    }

    // Bedrock stopReason "max_tokens" / OpenAI incomplete 사유 "max_output_tokens" — 절단은 다시 불러도 같은 길이에서 잘린다
    private static boolean isTruncated(String message) {
        return message != null && (message.contains("max_tokens") || message.contains("max_output_tokens"));
    }

    private static String bedrockReason(Throwable cause) {
        if (!BedrockTransientErrors.isRetryable(cause)) {
            return null;
        }
        if (cause instanceof AwsServiceException aws) {
            return aws.isThrottlingException() ? "throttle" : "server_error";
        }
        return cause instanceof SdkClientException ? "client_error" : null;
    }

    // 429 → throttle, 5xx → server_error, HTTP 응답 없음(-1, 타임아웃 제외) → client_error.
    // 그 외 4xx·200 본문 오류(INVALID_JSON·EMPTY_SUMMARY)·타임아웃은 즉시 실패 — Bedrock 과 같은 기준
    private static String openAiReason(OpenAiApiException e) {
        int status = e.statusCode();
        if (status == 429) {
            return "throttle";
        }
        if (status >= 500) {
            return "server_error";
        }
        if (status == -1) {
            return isOpenAiTimeout(e) ? null : "client_error";
        }
        return null;
    }

    // OpenRouter(DEV-700) — OpenAI 와 같은 HTTP 상태 기준. 5xx 에는 OpenRouter 고유 상태(502·529 업스트림 오류, 524 타임아웃)가 포함된다.
    // 402(크레딧 소진)·404(고정한 업스트림에 가용 엔드포인트 없음)는 다시 불러도 같은 결과라 다른 4xx 와 함께 즉시 실패.
    // 전송이 같은 Apache HttpClient 라 타임아웃 판정(isOpenAiTimeout)도 공유한다
    private static String openRouterReason(OpenRouterApiException e) {
        int status = e.statusCode();
        if (status == 429) {
            return "throttle";
        }
        if (status >= 500) {
            return "server_error";
        }
        if (status == -1) {
            return isOpenAiTimeout(e) ? null : "client_error";
        }
        return null;
    }

    // 벤더 공통 타임아웃 판정 — 여기서는 재시도하지 않지만, 출력이 짧은 단계(route, DEV-630)가 스스로 다시 부를지 정할 때 쓴다
    public static boolean isTimeout(Throwable e) {
        return BedrockTransientErrors.isTimeout(e) || isOpenAiTimeout(e);
    }

    // OpenAI 전송(Apache HttpClient, DEV-647)의 읽기·연결 타임아웃은 SocketTimeoutException·ConnectTimeoutException, 풀 대기 초과는
    // ConnectionRequestTimeoutException — 모두 InterruptedIOException 하위로 ResourceAccessException 원인 체인에 감싸여 온다.
    // HttpTimeoutException 은 JDK HttpClient 의 읽기 타임아웃(다른 호출 경로 호환용으로 유지)
    private static boolean isOpenAiTimeout(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof HttpTimeoutException || t instanceof InterruptedIOException) {
                return true;
            }
        }
        return false;
    }

    // 지수 백오프와 벤더가 알려준 Retry-After(OpenAI 429) 중 긴 쪽 — 벤더가 "n초 뒤"라고 했는데 더 일찍 두드리면 또 429 다.
    // Retry-After 는 MAX_RETRY_AFTER 까지만. Bedrock 스로틀은 헤더를 주지 않아 백오프만 쓴다.
    Duration waitBefore(RuntimeException e, int attempt) {
        Duration wait = backoff(attempt);
        Optional<Duration> vendorRetryAfter = switch (e) {
            case OpenAiApiException openAi -> openAi.retryAfter();
            case OpenRouterApiException openRouter -> openRouter.retryAfter();
            default -> Optional.empty();
        };
        if (vendorRetryAfter.isPresent()) {
            Duration retryAfter = vendorRetryAfter.get();
            if (retryAfter.compareTo(MAX_RETRY_AFTER) > 0) {
                retryAfter = MAX_RETRY_AFTER;
            }
            if (retryAfter.compareTo(wait) > 0) {
                wait = retryAfter;
            }
        }
        return wait;
    }

    // 지수 백오프(1s → 2s) + 지터(0~50%) — 같은 잡의 파일들이 동시에 스로틀되면 같은 순간에 재시도하지 않게.
    private Duration backoff(int attempt) {
        long baseMs = delay.toMillis() * (1L << (attempt - 1));
        long jitterMs = baseMs == 0 ? 0 : ThreadLocalRandom.current().nextLong(baseMs / 2 + 1);
        return Duration.ofMillis(baseMs + jitterMs);
    }

    private static void sleep(Duration duration) {
        if (duration.isZero()) {
            return;
        }
        try {
            Thread.sleep(duration.toMillis());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("재시도 대기 중 인터럽트", e);
        }
    }
}
