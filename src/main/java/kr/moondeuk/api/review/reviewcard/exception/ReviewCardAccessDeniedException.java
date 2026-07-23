package kr.moondeuk.api.review.reviewcard.exception;

public class ReviewCardAccessDeniedException extends RuntimeException {
    public ReviewCardAccessDeniedException(String quizId) {
        super("해당 복습 카드에 접근할 권한이 없습니다: " + quizId);
    }
}
