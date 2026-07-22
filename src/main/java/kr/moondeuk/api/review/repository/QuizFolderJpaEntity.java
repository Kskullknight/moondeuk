package kr.moondeuk.api.review.repository;

import jakarta.persistence.CascadeType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.OneToMany;
import jakarta.persistence.Table;
import kr.moondeuk.api.review.domain.SourceType;

import java.time.Instant;
import java.util.List;

@Entity
@Table(name = "quiz_folder")
class QuizFolderJpaEntity {

    @Id
    @Column(name = "folder_id")
    String id;

    @Column(name = "owner_id", nullable = false)
    String ownerId;

    @Enumerated(EnumType.STRING)
    @Column(name = "source_type", nullable = false)
    SourceType sourceType;

    @Column(name = "source_id", nullable = false)
    String sourceId;

    @Column(nullable = false, length = 1024)
    String name;

    @Column(nullable = false)
    boolean active;

    @Column(name = "created_at", nullable = false, updatable = false)
    Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    Instant updatedAt;

    @OneToMany(cascade = CascadeType.ALL, orphanRemoval = true)
    @JoinColumn(name = "folder_id")
    List<QuizJpaEntity> quizzes;

    protected QuizFolderJpaEntity() {
    }

    QuizFolderJpaEntity(String id, String ownerId, SourceType sourceType, String sourceId,
                        String name, boolean active, Instant createdAt, Instant updatedAt,
                        List<QuizJpaEntity> quizzes) {
        this.id = id;
        this.ownerId = ownerId;
        this.sourceType = sourceType;
        this.sourceId = sourceId;
        this.name = name;
        this.active = active;
        this.createdAt = createdAt;
        this.updatedAt = updatedAt;
        this.quizzes = quizzes;
    }

    /** 관리 엔티티의 스칼라 필드를 in-place 업데이트한다. 퀴즈 컬렉션은 Impl에서 diff로 반영한다. */
    void updateFrom(String name, boolean active, Instant updatedAt) {
        this.name = name;
        this.active = active;
        this.updatedAt = updatedAt;
    }
}
