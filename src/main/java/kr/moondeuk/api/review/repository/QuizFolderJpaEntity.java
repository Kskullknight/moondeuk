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

    @Column(name = "member_id", nullable = false)
    String memberId;

    @Enumerated(EnumType.STRING)
    @Column(name = "source_type", nullable = false)
    SourceType sourceType;

    @Column(name = "file_id", nullable = false)
    String fileId;

    @Column(nullable = false, length = 1024)
    String name;

    @Column(nullable = false)
    boolean active;

    @Column(name = "is_deleted", nullable = false)
    boolean deleted;

    @Column(name = "created_at", nullable = false, updatable = false)
    Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    Instant updatedAt;

    @OneToMany(cascade = CascadeType.ALL, orphanRemoval = true)
    @JoinColumn(name = "folder_id")
    List<QuizJpaEntity> quizzes;

    protected QuizFolderJpaEntity() {
    }

    QuizFolderJpaEntity(String id, String memberId, SourceType sourceType, String fileId,
                        String name, boolean active, Instant createdAt, Instant updatedAt,
                        List<QuizJpaEntity> quizzes) {
        this.id = id;
        this.memberId = memberId;
        this.sourceType = sourceType;
        this.fileId = fileId;
        this.name = name;
        this.active = active;
        this.deleted = false;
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
