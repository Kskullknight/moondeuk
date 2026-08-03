package kr.moondeuk.api.review.reviewlog.repository;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import kr.moondeuk.api.review.reviewlog.domain.Grade;

import java.time.Instant;

@Entity
@Table(name = "review_log")
class ReviewLogJpaEntity {

    @Id
    String id;

    @Column(name = "quiz_id", nullable = false)
    String quizId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    Grade grade;

    @Column(name = "overdue_days", nullable = false)
    int overdueDays;

    @Column(name = "reviewed_at", nullable = false)
    Instant reviewedAt;

    protected ReviewLogJpaEntity() {
    }

    ReviewLogJpaEntity(String id, String quizId, Grade grade, int overdueDays, Instant reviewedAt) {
        this.id = id;
        this.quizId = quizId;
        this.grade = grade;
        this.overdueDays = overdueDays;
        this.reviewedAt = reviewedAt;
    }
}
