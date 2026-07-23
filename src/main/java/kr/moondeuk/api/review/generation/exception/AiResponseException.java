package kr.moondeuk.api.review.generation.exception;

public class AiResponseException extends RuntimeException {
    public AiResponseException(int statusCode) {
        super("AI 응답을 가져오는 데 실패했습니다. HTTP 상태 코드 : " + statusCode);
    }
}
