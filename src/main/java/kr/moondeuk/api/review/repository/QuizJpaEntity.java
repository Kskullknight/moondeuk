package kr.moondeuk.api.review.repository;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;

@Entity
@Table(name = "quiz")
class QuizJpaEntity {

    @Id
    @Column(name = "quiz_id")
    String id;

    @Column(nullable = false, columnDefinition = "TEXT")
    String question;

    @Column(nullable = false, columnDefinition = "TEXT")
    String answer;

    @Column(nullable = false)
    boolean active;

    @Column(name = "created_at", nullable = false, updatable = false)
    Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    Instant updatedAt;

    protected QuizJpaEntity() {
    }

    QuizJpaEntity(String id, String question, String answer, boolean active,
                  Instant createdAt, Instant updatedAt) {
        this.id = id;
        this.question = question;
        this.answer = answer;
        this.active = active;
        this.createdAt = createdAt;
        this.updatedAt = updatedAt;
    }

    /** 관리 엔티티를 도메인 상태로 in-place 업데이트한다. */
    void updateFrom(String question, String answer, boolean active, Instant updatedAt) {
        this.question = question;
        this.answer = answer;
        this.active = active;
        this.updatedAt = updatedAt;
    }
}
