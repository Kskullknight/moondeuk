package kr.moondeuk.api.review.generation.exception;

// LLM 입력 토큰 계산 실패 — FailureType으로 실패 유형을 구분한다. 자동 폴백 없이 호출자가 유형별로 판단한다.
public class TokenCountException extends RuntimeException {

    public enum FailureType {
        UNSUPPORTED_MODEL_OR_INPUT, // 미지원 모델·미지원 입력 블록(과소계산 방지를 위한 명시적 거부 포함)
        INVALID_MEDIA,              // 손상된 PDF·이미지 등 미디어 해석 실패
        PROVIDER_FAILURE            // 권한·네트워크·비정상 응답 등 provider 측 실패
    }

    private final FailureType failureType;

    public TokenCountException(FailureType failureType, String message) {
        super(message);
        this.failureType = failureType;
    }

    public TokenCountException(FailureType failureType, String message, Throwable cause) {
        super(message, cause);
        this.failureType = failureType;
    }

    public FailureType failureType() {
        return failureType;
    }
}
