package kr.moondeuk.api.review.topic.domain;

import java.util.List;

public interface ConceptRepository {

    List<Concept> saveAll(List<Concept> concepts);

    List<Concept> findAllByTopicIdIn(List<String> topicIds);

    void deleteAllByTopicIdIn(List<String> topicIds);
}
