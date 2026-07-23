package kr.moondeuk.api.review.reviewcard.repository;

import kr.moondeuk.api.review.reviewcard.domain.ReviewCard;

import java.util.Optional;

public interface ReviewCardRepository {

    ReviewCard save(ReviewCard card);

    Optional<ReviewCard> findByQuizId(String quizId);
}
