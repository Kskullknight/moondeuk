package kr.moondeuk.api.review.generation.exception;

public class QuizJsonParseException extends RuntimeException {
    public QuizJsonParseException(Throwable cause) {
        super("LLM 응답을 퀴즈 JSON으로 파싱할 수 없습니다.", cause);
    }
}
