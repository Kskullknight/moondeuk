package kr.moondeuk.api.review.quiz.exception;

// 비즈니스 정책: 퀴즈는 유효한 객관식 보기를 가져야 한다. 보기 없음/불량은 오류다.
public class EmptyQuizChoicesException extends RuntimeException {
    public EmptyQuizChoicesException() {
        super("퀴즈는 유효한 객관식 보기를 가져야 합니다.");
    }
}
