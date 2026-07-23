package kr.moondeuk.api.review.quiz.repository;

import jakarta.persistence.CascadeType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.OneToMany;
import jakarta.persistence.Table;
import kr.moondeuk.api.review.quiz.domain.Quiz;
import kr.moondeuk.api.review.quiz.domain.QuizFolder;
import kr.moondeuk.api.review.quiz.domain.SourceType;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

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

    static QuizFolderJpaEntity from(QuizFolder folder) {
        List<QuizJpaEntity> quizEntities = folder.getQuizzes().stream()
                .map(QuizJpaEntity::from)
                .collect(Collectors.toCollection(ArrayList::new));
        return new QuizFolderJpaEntity(folder.getId(), folder.getMemberId(), folder.getSourceType(),
                folder.getFileId(), folder.getName(), folder.isActive(),
                folder.getCreatedAt(), folder.getUpdatedAt(), quizEntities);
    }

    QuizFolder toQuizFolder() {
        List<Quiz> activeQuizzes = quizzes.stream()
                .filter(quizEntity -> !quizEntity.deleted)
                .map(quizEntity -> quizEntity.toQuiz(id))
                .toList();
        return QuizFolder.reconstitute(id, memberId, sourceType, fileId, name, active,
                createdAt, updatedAt, activeQuizzes);
    }

    /** 폴더와 포함된 퀴즈 전체를 soft-delete 한다. 복습 대기열 쿼리가 deleted를 필터링한다. */
    void markDeleted() {
        this.deleted = true;
        quizzes.forEach(QuizJpaEntity::markDeleted);
    }

    /** 관리 엔티티의 스칼라 필드를 in-place 업데이트한다. 퀴즈 컬렉션은 Impl에서 diff로 반영한다. */
    void updateFrom(String name, boolean active, Instant updatedAt) {
        this.name = name;
        this.active = active;
        this.updatedAt = updatedAt;
    }
}
