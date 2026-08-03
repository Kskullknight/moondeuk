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
        this.state = state;
        this.dueAt = dueAt;
        this.lastReviewedAt = lastReviewedAt;
    }

    void updateFrom(Double stability, Double difficulty, ReviewCardState state,
                    Instant dueAt, Instant lastReviewedAt) {
        this.stability = stability;
        this.difficulty = difficulty;
        this.state = state;
        this.dueAt = dueAt;
        this.lastReviewedAt = lastReviewedAt;
    }
}
