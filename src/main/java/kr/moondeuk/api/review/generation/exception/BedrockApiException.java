package kr.moondeuk.api.review.generation.exception;

// 메시지는 잡 상태 API로 클라이언트에 그대로 노출된다 — AWS 상세 errorMessage는 담지 않는다(로그로만).
public class BedrockApiException extends RuntimeException {
    public BedrockApiException(String errorCode, int statusCode, Throwable cause) {
        super("AI 퀴즈 생성에 실패했습니다. (Bedrock 오류 코드: " + errorCode + ", HTTP " + statusCode + ")", cause);
    }

    // 네트워크 등 에러코드가 없는 클라이언트측 실패용 — SDK 내부 메시지는 노출하지 않는다.
    public BedrockApiException(Throwable cause) {
        super("AI 퀴즈 생성에 실패했습니다. (Bedrock 연결 오류)", cause);
    }
}
