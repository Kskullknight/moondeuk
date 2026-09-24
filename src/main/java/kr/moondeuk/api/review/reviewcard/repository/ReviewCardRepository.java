package kr.moondeuk.api.review.reviewcard.repository;

import kr.moondeuk.api.review.reviewcard.domain.ReviewCard;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface ReviewCardRepository {

    ReviewCard save(ReviewCard card);

    // 채점 반영 전용 조건부 갱신(DEV-536) — due 가 읽었을 때 그대로일 때만 쓴다.
    // false 면 그 사이 다른 요청이 채점한 것이므로 호출자는 중복 채점(409)으로 처리한다.
    boolean saveIfDueUnchanged(ReviewCard card, Instant expectedDueAt);

    Optional<ReviewCard> findByQuizId(String quizId);

    // 퀴즈 목록에 복습 메타를 붙일 때 쓰는 배치 조회 — 카드가 없는 quizId는 결과에서 빠진다.
    List<ReviewCard> findAllByQuizIds(List<String> quizIds);
}
