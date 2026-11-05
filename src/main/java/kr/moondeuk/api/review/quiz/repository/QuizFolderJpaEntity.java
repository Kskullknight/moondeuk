package kr.moondeuk.api.review.quiz.repository;

import jakarta.persistence.CascadeType;
import jakarta.persistence.CollectionTable;
import jakarta.persistence.Column;
import jakarta.persistence.ElementCollection;
import jakarta.persistence.Embeddable;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.OneToMany;
import jakarta.persistence.Table;
import kr.moondeuk.api.review.quiz.domain.Quiz;
import kr.moondeuk.api.review.quiz.domain.QuizFolder;
import kr.moondeuk.api.review.quiz.domain.QuizFolderPurpose;
import kr.moondeuk.api.review.quiz.domain.QuizFolderSource;
import kr.moondeuk.api.review.quiz.domain.SourceType;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

@Entity
@Table(name = "quiz_folder")
public class QuizFolderJpaEntity {

    @Id
    @Column(name = "folder_id")
    String id;

    @Column(name = "member_id", nullable = false)
    String memberId;

    @Column(nullable = false, length = 1024)
    String name;

    @Column(nullable = false)
    boolean active;

    @Column(name = "is_deleted", nullable = false)
    boolean deleted;

    // 가입 시 시드되는 예시 폴더 여부(DEV-394)
    @Column(name = "is_example", nullable = false)
    boolean example;

    // 리그 문제집 여부(리그 v3, V21). 소유자 조회는 NORMAL 만 본다
    @Enumerated(EnumType.STRING)
    @Column(name = "purpose", nullable = false, length = 20)
    QuizFolderPurpose purpose = QuizFolderPurpose.NORMAL;
    // V27(DEV-694) — 생성 중 표식. 저장(save)·updateFrom 은 건드리지 않고 생성 시 값과 releaseGenerating(네이티브)으로만 바뀐다
    @Column(name = "generating_job_id", length = 36, updatable = false)
    String generatingJobId;

    @Column(name = "created_at", nullable = false, updatable = false)
    Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    Instant updatedAt;

    @ElementCollection(fetch = FetchType.LAZY)
    @CollectionTable(name = "quiz_folder_source", joinColumns = @JoinColumn(name = "folder_id"))
    List<QuizFolderSourceEmbeddable> sources = new ArrayList<>();

    @OneToMany(cascade = CascadeType.ALL, orphanRemoval = true)
    @JoinColumn(name = "folder_id")
    List<QuizJpaEntity> quizzes;

    @Embeddable
    static class QuizFolderSourceEmbeddable {
        @Column(name = "file_id", nullable = false)
        String fileId;

        @Enumerated(EnumType.STRING)
        @Column(name = "source_type", nullable = false, length = 20)
        SourceType sourceType;

        protected QuizFolderSourceEmbeddable() {
        }

        QuizFolderSourceEmbeddable(String fileId, SourceType sourceType) {
            this.fileId = fileId;
            this.sourceType = sourceType;
        }

        QuizFolderSource toDomain() {
            return new QuizFolderSource(fileId, sourceType);
        }

        static QuizFolderSourceEmbeddable from(QuizFolderSource source) {
            return new QuizFolderSourceEmbeddable(source.fileId(), source.sourceType());
        }
    }

    protected QuizFolderJpaEntity() {
    }

    QuizFolderJpaEntity(String id, String memberId, List<QuizFolderSourceEmbeddable> sources,
                        String name, boolean active, boolean example,
                        Instant createdAt, Instant updatedAt,
                        List<QuizJpaEntity> quizEntities) {
        this.id = id;
        this.memberId = memberId;
        this.sources = sources;
        this.name = name;
        this.active = active;
        this.example = example;
        this.deleted = false;
        this.createdAt = createdAt;
        this.updatedAt = updatedAt;
        this.quizzes = quizEntities;
    }

    static QuizFolderJpaEntity from(QuizFolder folder) {
        List<QuizJpaEntity> quizEntities = folder.getQuizzes().stream()
                .map(QuizJpaEntity::from)
                .collect(Collectors.toCollection(ArrayList::new));
        List<QuizFolderSourceEmbeddable> sourceEntities = folder.getSources().stream()
                .map(QuizFolderSourceEmbeddable::from)
                .collect(Collectors.toCollection(ArrayList::new));
        QuizFolderJpaEntity entity = new QuizFolderJpaEntity(folder.getId(), folder.getMemberId(), sourceEntities,
                folder.getName(), folder.isActive(), folder.isExample(),
                folder.getCreatedAt(), folder.getUpdatedAt(), quizEntities);
        entity.purpose = folder.getPurpose();
        entity.generatingJobId = folder.getGeneratingJobId();
        return entity;
    }

    QuizFolder toQuizFolder() {
        List<Quiz> activeQuizzes = quizzes.stream()
                .filter(quizEntity -> !quizEntity.deleted)
                .map(quizEntity -> quizEntity.toQuiz(id))
                .toList();
        List<QuizFolderSource> domainSources = sources.stream()
                .map(QuizFolderSourceEmbeddable::toDomain)
                .toList();
        return QuizFolder.reconstitute(id, memberId, domainSources, name, active, example, purpose,
                createdAt, updatedAt, activeQuizzes, generatingJobId);
    }

    /** 폴더와 포함된 퀴즈 전체를 soft-delete 한다. 복습 대기열 쿼리가 deleted를 필터링한다. */
    void markDeleted() {
        this.deleted = true;
        quizzes.forEach(QuizJpaEntity::markDeleted);
    }

    public String getId() {
        return id;
    }

    public List<QuizJpaEntity> getQuizzes() {
        return quizzes;
    }

    /** 관리 엔티티의 스칼라 필드를 in-place 업데이트한다. 퀴즈 컬렉션은 Impl에서 diff로 반영한다. */
    void updateFrom(String name, boolean active, QuizFolderPurpose purpose, Instant updatedAt) {
        this.name = name;
        this.active = active;
        this.purpose = purpose;
        this.updatedAt = updatedAt;
    }
}
