package kr.moondeuk.api.review.reviewlog.repository;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import kr.moondeuk.api.review.reviewlog.domain.Grade;
import kr.moondeuk.api.review.reviewlog.domain.ReviewSource;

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

    // 리포트용(DEV-626, V18). 기존 행·미전송은 null.
    @Column(name = "selected_choice", length = 2000)
    String selectedChoice;

    @Enumerated(EnumType.STRING)
    @Column(name = "source", length = 20)
    ReviewSource source;

    protected ReviewLogJpaEntity() {
    }

    ReviewLogJpaEntity(String id, String quizId, Grade grade, int overdueDays, Instant reviewedAt,
                       String selectedChoice, ReviewSource source) {
        this.id = id;
        this.quizId = quizId;
        this.grade = grade;
        this.overdueDays = overdueDays;
        this.reviewedAt = reviewedAt;
        this.selectedChoice = selectedChoice;
        this.source = source;
    }
}
