package kr.moondeuk.api.review.generation.infrastructure.ai.bedrock;

import io.micrometer.core.instrument.MeterRegistry;
import kr.moondeuk.api.review.generation.exception.BedrockApiException;
import kr.moondeuk.api.review.generation.exception.QuizJsonParseException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.awscore.exception.AwsServiceException;
import software.amazon.awssdk.core.exception.SdkClientException;

import java.time.Duration;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Supplier;

// 생성 계열 Bedrock 호출(생성·요약·개념 추출·변환)의 일시 오류 재시도 (DEV-576).
// 공유 BedrockRuntimeClient 는 max-attempts=1 이라 SDK 가 재시도하지 않는다 — 값비싼 호출을 무차별로 두 번 돌리지
// 않기 위해서다. 대신 여기서 사유를 가려 리프 호출 단위로만 다시 부른다(파일 단위 재시도는 클러스터 하나의 429 에
// 임베딩·요약·생성 전체를 반복하므로 제외).
//  - 스로틀(429)·5xx·연결 오류: maxRetries 까지. 첫 호출이 거절된 것이라 추가 과금 없음
//  - 응답 JSON 파싱 실패(stopReason 이 max_tokens 가 아닌 경우): 1회만. 출력이 비결정적이라 재호출로 대개 정상이지만
//    두 번 과금이라 상한을 따로 둔다. max_tokens 절단은 다시 불러도 같은 길이에서 잘리므로 제외
//  - 타임아웃·400·403·404·도메인 예외: 즉시 실패(BedrockTransientErrors)
// 재시도로 살아난 건은 Sentry 에 가지 않으므로 WARN 로그와 quiz.generation.retried 카운터(operation·reason)로 관측한다.
@Slf4j
@Component
public class BedrockGenerationRetry {

    static final String METRIC = "quiz.generation.retried";
    private static final int JSON_PARSE_MAX_RETRIES = 1;

    private final int maxRetries;
    private final Duration delay;
    private final MeterRegistry meterRegistry;

    public BedrockGenerationRetry(@Value("${app.ai.bedrock.generation.max-retries:2}") int maxRetries,
                                  @Value("${app.ai.bedrock.generation.retry-delay:PT1S}") Duration delay,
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
        int retries = 0;
        int jsonParseRetries = 0;
        while (true) {
            try {
                return call.get();
            } catch (RuntimeException e) {
                String reason = retryReason(e);
                boolean exhausted = reason == null || retries >= maxRetries
                        || ("json_parse".equals(reason) && jsonParseRetries >= JSON_PARSE_MAX_RETRIES);
                if (exhausted) {
                    throw e;
                }
                retries++;
                if ("json_parse".equals(reason)) {
                    jsonParseRetries++;
                }
                meterRegistry.counter(METRIC, "operation", operation, "reason", reason).increment();
                log.warn("Bedrock {} 재시도 [reason={}, attempt={}/{}]: {}", operation, reason,
                        retries + 1, maxRetries + 1, e.getMessage());
                sleep(backoff(retries));
            }
        }
    }

    // null 이면 재시도하지 않는다. BedrockApiException 은 원인(AWS 예외)으로 판정한다.
    private static String retryReason(RuntimeException e) {
        if (e instanceof QuizJsonParseException) {
            return e.getMessage() != null && e.getMessage().contains("max_tokens") ? null : "json_parse";
        }
        if (!(e instanceof BedrockApiException) || e.getCause() == null) {
            return null;
        }
        Throwable cause = e.getCause();
        if (!BedrockTransientErrors.isRetryable(cause)) {
            return null;
        }
        if (cause instanceof AwsServiceException aws) {
            return aws.isThrottlingException() ? "throttle" : "server_error";
        }
        return cause instanceof SdkClientException ? "client_error" : null;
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
