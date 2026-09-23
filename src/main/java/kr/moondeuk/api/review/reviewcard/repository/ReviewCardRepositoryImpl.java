package kr.moondeuk.api.review.reviewcard.repository;

import kr.moondeuk.api.review.reviewcard.domain.ReviewCard;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

@Repository
public class ReviewCardRepositoryImpl implements ReviewCardRepository {

    private final ReviewCardJpaRepository jpa;

    public ReviewCardRepositoryImpl(ReviewCardJpaRepository jpa) {
        this.jpa = jpa;
    }

    @Override
    public ReviewCard save(ReviewCard card) {
        Optional<ReviewCardJpaEntity> existing = jpa.findById(card.getQuizId());
        if (existing.isPresent()) {
            // 카드는 quizId 1:1이므로 재저장은 in-place 갱신(스칼라 필드만 변경)
            ReviewCardJpaEntity managed = existing.get();
            managed.updateFrom(card.getStability(), card.getDifficulty(), card.getState(),
                    card.getDueAt(), card.getLastReviewedAt());
            jpa.save(managed);
        } else {
            jpa.save(toEntity(card));
        }
        return card;
    }

    @Override
    public boolean saveIfDueUnchanged(ReviewCard card, Instant expectedDueAt) {
        return jpa.updateIfDueMatches(card.getQuizId(), card.getStability(), card.getDifficulty(),
                card.getState(), card.getDueAt(), card.getLastReviewedAt(), expectedDueAt) == 1;
    }

    @Override
    public Optional<ReviewCard> findByQuizId(String quizId) {
        return jpa.findById(quizId).map(ReviewCardRepositoryImpl::toDomain);
    }

    // 단일 IN 쿼리로 한 번에 읽는다(퀴즈당 조회로 N+1이 되지 않게).
    @Override
    public List<ReviewCard> findAllByQuizIds(List<String> quizIds) {
        if (quizIds.isEmpty()) {
            return List.of();
        }
        return jpa.findAllById(quizIds).stream()
                .map(ReviewCardRepositoryImpl::toDomain)
                .toList();
    }

    private static ReviewCardJpaEntity toEntity(ReviewCard c) {
        return new ReviewCardJpaEntity(c.getQuizId(), c.getStability(), c.getDifficulty(),
                c.getState(), c.getDueAt(), c.getLastReviewedAt());
    }

    private static ReviewCard toDomain(ReviewCardJpaEntity e) {
        return ReviewCard.reconstitute(e.quizId, e.stability, e.difficulty, e.state,
                e.dueAt, e.lastReviewedAt);
    }
}
