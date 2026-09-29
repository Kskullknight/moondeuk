package kr.moondeuk.api.review.generation.exception;

// LLM 입력 토큰 계산 실패 — FailureType으로 실패 유형을 구분한다. 자동 폴백 없이 호출자가 유형별로 판단한다.
public class TokenCountException extends RuntimeException {

    public enum FailureType {
        UNSUPPORTED_MODEL_OR_INPUT, // 미지원 모델·미지원 입력 블록(과소계산 방지를 위한 명시적 거부 포함)
        INVALID_MEDIA,              // 손상된 PDF·이미지 등 미디어 해석 실패
        INPUT_TOO_LONG,             // provider가 입력이 너무 길다며 계산 자체를 거절 — 계산조차 안 되는 입력은 모델에도 못 넣는다
        PROVIDER_FAILURE            // 권한·네트워크·비정상 응답 등 provider 측 실패
    }

    private final FailureType failureType;
    private final Integer inputTokens; // INPUT_TOO_LONG 에서만 채워진다(거절 응답의 토큰 수 + 로컬 이미지 토큰)

    public TokenCountException(FailureType failureType, String message) {
        this(failureType, message, null, null);
    }

    public TokenCountException(FailureType failureType, String message, Throwable cause) {
        this(failureType, message, null, cause);
    }

    // INPUT_TOO_LONG 은 토큰 수 없이는 만들 수 없다 — 정책이 inputTokens() 를 그대로 상한 초과 응답에 싣기 때문이다.
    public static TokenCountException inputTooLong(String message, int inputTokens, Throwable cause) {
        return new TokenCountException(FailureType.INPUT_TOO_LONG, message, inputTokens, cause);
    }

    private TokenCountException(FailureType failureType, String message, Integer inputTokens, Throwable cause) {
        super(message, cause);
        if (failureType == FailureType.INPUT_TOO_LONG && inputTokens == null) {
            throw new IllegalArgumentException("INPUT_TOO_LONG 은 inputTokens 가 필요합니다. inputTooLong()을 쓰세요.");
        }
        this.failureType = failureType;
        this.inputTokens = inputTokens;
    }

    public FailureType failureType() {
        return failureType;
    }

    public int inputTokens() {
        if (inputTokens == null) {
            throw new IllegalStateException("inputTokens 는 INPUT_TOO_LONG 에서만 제공됩니다: " + failureType);
        }
        return inputTokens;
    }
}
