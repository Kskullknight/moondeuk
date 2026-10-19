package kr.moondeuk.api.review.topic.repository;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import kr.moondeuk.api.review.topic.domain.KnowledgeType;
import kr.moondeuk.api.review.topic.domain.Topic;

import java.time.Instant;

@Entity
@Table(name = "topic")
class TopicJpaEntity {

    @Id
    @Column(name = "topic_id", length = 36)
    String id;

    @Column(name = "folder_id", nullable = false, length = 36)
    String folderId;

    @Column(name = "file_id", nullable = false, length = 255)
    String fileId;

    @Column(nullable = false)
    int seq;

    @Column(nullable = false, length = 100)
    String title;

    @Column(name = "source_text", nullable = false, columnDefinition = "MEDIUMTEXT")
    String sourceText;

    @Enumerated(EnumType.STRING)
    @Column(name = "knowledge_type", nullable = false, length = 20)
    KnowledgeType knowledgeType;

    @Column(name = "created_at", nullable = false, updatable = false)
    Instant createdAt;

    protected TopicJpaEntity() {
    }

    static TopicJpaEntity from(Topic t) {
        TopicJpaEntity e = new TopicJpaEntity();
        e.id = t.getId();
        e.folderId = t.getFolderId();
        e.fileId = t.getFileId();
        e.seq = t.getSeq();
        e.title = t.getTitle();
        e.sourceText = t.getSourceText();
        e.knowledgeType = t.getKnowledgeType();
        e.createdAt = t.getCreatedAt();
        return e;
    }

    Topic toTopic() {
        return Topic.reconstitute(id, folderId, fileId, seq, title, sourceText, knowledgeType, createdAt);
    }
}
