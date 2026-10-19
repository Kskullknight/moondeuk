package kr.moondeuk.api.review.topic.repository;

import kr.moondeuk.api.review.topic.domain.Concept;
import kr.moondeuk.api.review.topic.domain.ConceptRepository;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
public class ConceptRepositoryImpl implements ConceptRepository {

    private final ConceptJpaRepository jpa;

    public ConceptRepositoryImpl(ConceptJpaRepository jpa) {
        this.jpa = jpa;
    }

    @Override
    public List<Concept> saveAll(List<Concept> concepts) {
        jpa.saveAll(concepts.stream().map(ConceptJpaEntity::from).toList());
        return concepts;
    }

    @Override
    public List<Concept> findAllByTopicIdIn(List<String> topicIds) {
        return topicIds.isEmpty() ? List.of()
                : jpa.findAllByTopicIdInOrderByCreatedAtAsc(topicIds).stream().map(ConceptJpaEntity::toConcept).toList();
    }

    @Override
    public void deleteAllByTopicIdIn(List<String> topicIds) {
        if (!topicIds.isEmpty()) {
            jpa.deleteAllByTopicIdIn(topicIds);
        }
    }
}
