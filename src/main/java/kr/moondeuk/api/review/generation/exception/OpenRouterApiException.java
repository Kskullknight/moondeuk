package kr.moondeuk.api.review.generation.exception;

import java.time.Duration;
import java.util.Optional;

// 메시지는 워크벤치 파이프라인 결과·잡 상태로 노출된다 — OpenRouter 의 상세 message 는 담지 않는다(로그로만). OpenAiApiException 과 같은 형식.
// 벤더별 예외를 따로 두는 이유: GenerationRetry 가 벤더마다 상태 코드 → 재시도 사유를 가르고(OpenRouter 는 402·404 를 재시도하지 않는다),
// 메시지의 벤더명으로 어느 경로가 실패했는지 바로 알 수 있어야 한다 (DEV-700).
public class OpenRouterApiException extends RuntimeException {

    private final int statusCode;
    private final Duration retryAfter;

    public OpenRouterApiException(String errorCode, int statusCode, Throwable cause) {
        this(errorCode, statusCode, null, cause);
    }

    // retryAfter: 응답의 Retry-After 헤더(429 스로틀이 주로 보낸다). 없거나 해석 불가면 null — GenerationRetry 가 기본 백오프를 쓴다
    public OpenRouterApiException(String errorCode, int statusCode, Duration retryAfter, Throwable cause) {
        super("AI 퀴즈 생성에 실패했습니다. (OpenRouter 오류 코드: " + errorCode + ", HTTP " + statusCode + ")", cause);
        this.statusCode = statusCode;
        this.retryAfter = retryAfter;
    }

    // 네트워크·타임아웃 등 상태 코드가 없는 클라이언트측 실패용
    public OpenRouterApiException(Throwable cause) {
        super("AI 퀴즈 생성에 실패했습니다. (OpenRouter 연결 오류)", cause);
        this.statusCode = -1;
        this.retryAfter = null;
    }

    // -1 이면 연결 오류(HTTP 응답 없음)
    public int statusCode() {
        return statusCode;
    }

    public Optional<Duration> retryAfter() {
        return Optional.ofNullable(retryAfter);
    }
}
