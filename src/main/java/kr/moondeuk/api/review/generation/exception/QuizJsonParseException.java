package kr.moondeuk.api.review.generation.exception;

public class QuizJsonParseException extends RuntimeException {
    public QuizJsonParseException(Throwable cause) {
        super("LLM 응답을 퀴즈 JSON으로 파싱할 수 없습니다.", cause);
    }

    // stopReason(max_tokens 등)은 파싱 실패 원인을 알려주는 사실상의 에러코드라 메시지에 담는다.
    public QuizJsonParseException(String stopReason, Throwable cause) {
        super("LLM 응답을 퀴즈 JSON으로 파싱할 수 없습니다. (중단 사유: " + stopReason + ")", cause);
    }
}
