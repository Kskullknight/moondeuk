package kr.moondeuk.api.review.quiz.exception;

public class NoValidQuizException extends RuntimeException {
    public NoValidQuizException() {
        super("유효한 퀴즈가 하나도 없어 폴더를 생성할 수 없습니다.");
    }
}
