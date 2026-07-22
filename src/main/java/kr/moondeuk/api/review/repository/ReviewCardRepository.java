package kr.moondeuk.api.review.repository;

import kr.moondeuk.api.review.domain.ReviewCard;

import java.util.Optional;

public interface ReviewCardRepository {

    ReviewCard save(ReviewCard card);

    Optional<ReviewCard> findByQuizId(String quizId);
}
