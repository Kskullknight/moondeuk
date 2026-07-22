package kr.moondeuk.api.review.repository;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import kr.moondeuk.api.review.domain.QuizGenerationStatus;

import java.time.Instant;

@Entity
@Table(name = "quiz_generation_job")
class QuizGenerationJobJpaEntity {

    @Id
    @Column(name = "job_id")
    String id;

    @Column(name = "member_id", nullable = false)
    String memberId;

    @Column(name = "connection_id", nullable = false)
    String connectionId;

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

    protected QuizGenerationJobJpaEntity() {
    }

    QuizGenerationJobJpaEntity(String id, String memberId, String connectionId, String sourceReference,
                               QuizGenerationStatus status, int progress, String folderId,
                               String errorMessage, Instant createdAt) {
        this.id = id;
        this.memberId = memberId;
        this.connectionId = connectionId;
        this.sourceReference = sourceReference;
        this.status = status;
        this.progress = progress;
        this.folderId = folderId;
        this.errorMessage = errorMessage;
        this.createdAt = createdAt;
    }

    /** 관리 엔티티를 도메인 상태로 in-place 업데이트한다. */
    void updateFrom(QuizGenerationStatus status, int progress, String folderId, String errorMessage) {
        this.status = status;
        this.progress = progress;
        this.folderId = folderId;
        this.errorMessage = errorMessage;
    }
}
