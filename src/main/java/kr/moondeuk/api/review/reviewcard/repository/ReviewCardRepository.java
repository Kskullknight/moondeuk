package kr.moondeuk.api.review.reviewcard.repository;

import kr.moondeuk.api.review.reviewcard.domain.ReviewCard;

import java.util.List;
import java.util.Optional;

public interface ReviewCardRepository {

    ReviewCard save(ReviewCard card);

    Optional<ReviewCard> findByQuizId(String quizId);

    // 퀴즈 목록에 복습 메타를 붙일 때 쓰는 배치 조회 — 카드가 없는 quizId는 결과에서 빠진다.
    List<ReviewCard> findAllByQuizIds(List<String> quizIds);
}
