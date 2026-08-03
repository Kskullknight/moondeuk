package kr.moondeuk.api.exam.repository;

import jakarta.persistence.*;
import kr.moondeuk.api.exam.domain.ExamStatus;
import org.hibernate.annotations.BatchSize;

import java.time.Instant;
import java.util.List;

@Entity
@Table(name = "exam")
class ExamJpaEntity {
    @Id
    String id;
    String ownerId;
    String name;
    @Enumerated(EnumType.STRING)
    ExamStatus status;
    int folderCount;
    Instant createdAt;
    Instant lastActivityAt;

    @OneToMany(cascade = CascadeType.ALL, orphanRemoval = true, fetch = FetchType.LAZY)
    @JoinColumn(name = "exam_id")
    @OrderBy("questionOrder ASC")
    @BatchSize(size = 100)
    List<ExamQuestionJpaEntity> questions;

    protected ExamJpaEntity() {}

    ExamJpaEntity(String id, String ownerId, String name, ExamStatus status, int folderCount,
                  Instant createdAt, Instant lastActivityAt, List<ExamQuestionJpaEntity> questions) {
        this.id = id;
        this.ownerId = ownerId;
        this.name = name;
        this.status = status;
        this.folderCount = folderCount;
        this.createdAt = createdAt;
        this.lastActivityAt = lastActivityAt;
        this.questions = questions;
    }

    /** 관리 엔티티를 도메인 상태로 in-place 업데이트한다. 컬렉션은 건드리지 않는다. */
    void updateFrom(ExamStatus status, Instant lastActivityAt) {
        this.status = status;
        this.lastActivityAt = lastActivityAt;
    }
}
