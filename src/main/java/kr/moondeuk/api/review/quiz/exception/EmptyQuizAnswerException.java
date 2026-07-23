package kr.moondeuk.api.review.quiz.exception;

public class EmptyQuizAnswerException extends RuntimeException {
    public EmptyQuizAnswerException() {
        super("퀴즈의 정답은 빈 값이 될 수 없습니다.");
    }
}
