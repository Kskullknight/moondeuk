package kr.moondeuk.api.review.reviewcard.exception;

public class ReviewCardNotFoundException extends RuntimeException {
    public ReviewCardNotFoundException(String quizId) {
        super("복습 카드를 찾을 수 없습니다: " + quizId);
    }
}
