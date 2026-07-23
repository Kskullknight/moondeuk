package kr.moondeuk.api.review.reviewcard.exception;

public class ReviewCardNotActiveException extends RuntimeException {
    public ReviewCardNotActiveException(String quizId) {
        super("비활성이거나 삭제된 복습 카드입니다: " + quizId);
    }
}
