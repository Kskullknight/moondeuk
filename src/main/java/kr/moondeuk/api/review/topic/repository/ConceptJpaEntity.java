package kr.moondeuk.api.review.topic.repository;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import kr.moondeuk.api.review.topic.domain.Concept;

import java.time.Instant;

@Entity
@Table(name = "concept")
class ConceptJpaEntity {

    @Id
    @Column(name = "concept_id", length = 36)
    String id;

    @Column(name = "topic_id", nullable = false, length = 36)
    String topicId;

    @Column(nullable = false, length = 255)
    String name;

    @Column(nullable = false, columnDefinition = "TEXT")
    String definition;

    @Column(name = "created_at", nullable = false, updatable = false)
    Instant createdAt;

    protected ConceptJpaEntity() {
    }

    static ConceptJpaEntity from(Concept c) {
        ConceptJpaEntity e = new ConceptJpaEntity();
        e.id = c.getId();
        e.topicId = c.getTopicId();
        e.name = c.getName();
        e.definition = c.getDefinition();
        e.createdAt = c.getCreatedAt();
        return e;
    }

    Concept toConcept() {
        return Concept.reconstitute(id, topicId, name, definition, createdAt);
    }
}
