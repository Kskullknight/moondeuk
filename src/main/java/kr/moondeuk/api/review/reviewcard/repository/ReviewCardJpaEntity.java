package kr.moondeuk.api.review.reviewcard.repository;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import kr.moondeuk.api.review.reviewcard.domain.ReviewCardState;

import java.time.Instant;

@Entity
@Table(name = "review_card")
class ReviewCardJpaEntity {

    @Id
    @Column(name = "quiz_id")
    String quizId;

    Double stability;

    Double difficulty;

    // 역대 최고 stability(DEV-412) — 폴더 진척도의 근거. 현재값과 달리 AGAIN 으로 깎이지 않는
    // 단조 증가 값이라, 진척도가 "학습 진도 달성"의 의미를 갖는다. 영속 계층에서만 유지한다
    // (도메인 ReviewCard 는 FSRS 계산에 이 값이 필요 없다).
    @Column(name = "max_stability")
    Double maxStability;

    @Enumerated(EnumType.STRING)
    ReviewCardState state;

    @Column(name = "due_at")
    Instant dueAt;

    @Column(name = "last_reviewed_at")
    Instant lastReviewedAt;

    protected ReviewCardJpaEntity() {
    }

    ReviewCardJpaEntity(String quizId, Double stability, Double difficulty, ReviewCardState state,
                        Instant dueAt, Instant lastReviewedAt) {
        this.quizId = quizId;
        this.stability = stability;
        this.difficulty = difficulty;
        this.maxStability = stability;
        this.state = state;
        this.dueAt = dueAt;
        this.lastReviewedAt = lastReviewedAt;
    }

    void updateFrom(Double stability, Double difficulty, ReviewCardState state,
                    Instant dueAt, Instant lastReviewedAt) {
        this.stability = stability;
        this.difficulty = difficulty;
        this.maxStability = maxOf(this.maxStability, stability);
        this.state = state;
        this.dueAt = dueAt;
        this.lastReviewedAt = lastReviewedAt;
    }

    private static Double maxOf(Double current, Double candidate) {
        if (current == null) {
            return candidate;
        }
        if (candidate == null) {
            return current;
        }
        return Math.max(current, candidate);
    }
}
