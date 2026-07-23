package kr.moondeuk.api.review.generation.repository;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import kr.moondeuk.api.review.generation.domain.QuizGenerationJob;
import kr.moondeuk.api.review.generation.domain.QuizGenerationStatus;
import kr.moondeuk.api.review.quiz.domain.SourceType;

import java.time.Instant;

@Entity
@Table(name = "quiz_generation_job")
class QuizGenerationJobJpaEntity {

    @Id
    @Column(name = "job_id")
    String id;

    @Column(name = "member_id", nullable = false)
    String memberId;

    @Enumerated(EnumType.STRING)
    @Column(name = "source_type", nullable = false)
    SourceType sourceType;

    @Column(name = "source_reference", nullable = false)
    String sourceReference;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    QuizGenerationStatus status;

    @Column(nullable = false)
    int progress;

    @Column(name = "folder_id")
    String folderId;

    @Column(name = "error_message", length = 1024)
    String errorMessage;

    @Column(name = "created_at", nullable = false, updatable = false)
    Instant createdAt;

    @Column(name = "updated_at")
    Instant updatedAt;

    protected QuizGenerationJobJpaEntity() {
    }

    QuizGenerationJobJpaEntity(String id, String memberId, SourceType sourceType, String sourceReference,
                               QuizGenerationStatus status, int progress, String folderId,
                               String errorMessage, Instant createdAt) {
        this.id = id;
        this.memberId = memberId;
        this.sourceType = sourceType;
        this.sourceReference = sourceReference;
        this.status = status;
        this.progress = progress;
        this.folderId = folderId;
        this.errorMessage = errorMessage;
        this.createdAt = createdAt;
        this.updatedAt = createdAt;
    }

    static QuizGenerationJobJpaEntity from(QuizGenerationJob job) {
        return new QuizGenerationJobJpaEntity(job.getId(), job.getMemberId(), job.getSourceType(),
                job.getSourceReference(), job.getStatus(), job.getProgress(), job.getFolderId(),
                job.getErrorMessage(), job.getCreatedAt());
    }

    QuizGenerationJob toQuizGenerationJob() {
        return QuizGenerationJob.reconstitute(id, memberId, sourceType, sourceReference,
                status, progress, folderId, errorMessage, createdAt);
    }

    /** 관리 엔티티를 도메인 상태로 in-place 업데이트한다. */
    void updateFrom(QuizGenerationStatus status, int progress, String folderId, String errorMessage) {
        this.status = status;
        this.progress = progress;
        this.folderId = folderId;
        this.errorMessage = errorMessage;
        this.updatedAt = Instant.now();
    }
}
