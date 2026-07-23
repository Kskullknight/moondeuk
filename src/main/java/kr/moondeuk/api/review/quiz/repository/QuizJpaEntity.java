package kr.moondeuk.api.review.quiz.repository;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import kr.moondeuk.api.review.quiz.domain.Quiz;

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

    // soft-delete (FR-QUIZ-11): 복습 이력이 quiz_id를 참조하므로 행을 지우지 않는다
    @Column(name = "is_deleted", nullable = false)
    boolean deleted;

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
        this.deleted = false;
        this.createdAt = createdAt;
        this.updatedAt = updatedAt;
    }

    static QuizJpaEntity from(Quiz quiz) {
        return new QuizJpaEntity(quiz.getId(), quiz.getQuestion(), quiz.getAnswer(),
                quiz.isActive(), quiz.getCreatedAt(), quiz.getUpdatedAt());
    }

    // folderId는 FK를 소유한 폴더 엔티티가 넘겨준다
    Quiz toQuiz(String folderId) {
        return Quiz.reconstitute(id, folderId, question, answer, active, createdAt, updatedAt);
    }

    /** 관리 엔티티를 도메인 상태로 in-place 업데이트한다. */
    void updateFrom(String question, String answer, boolean active, Instant updatedAt) {
        this.question = question;
        this.answer = answer;
        this.active = active;
        this.updatedAt = updatedAt;
    }

    void markDeleted() {
        this.deleted = true;
    }
}
