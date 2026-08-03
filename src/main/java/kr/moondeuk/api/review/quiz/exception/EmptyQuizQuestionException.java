package kr.moondeuk.api.review.quiz.exception;

public class EmptyQuizQuestionException extends RuntimeException {
    public EmptyQuizQuestionException() {
        super("퀴즈의 질문은 빈 값이 될 수 없습니다.");
    }
}