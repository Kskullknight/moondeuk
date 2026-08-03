package kr.moondeuk.api.review.reviewcard.exception;

public class ReviewCardAlreadyReviewedException extends RuntimeException {
    public ReviewCardAlreadyReviewedException(String quizId) {
        super("이미 채점되어 다음 복습 주기를 기다리는 카드입니다: " + quizId);
    }
}
