package kr.moondeuk.api.review.topic.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;

interface ConceptJpaRepository extends JpaRepository<ConceptJpaEntity, String> {

    List<ConceptJpaEntity> findAllByTopicIdInOrderByCreatedAtAsc(List<String> topicIds);

    @Modifying
    @Query("DELETE FROM ConceptJpaEntity c WHERE c.topicId IN :topicIds")
    void deleteAllByTopicIdIn(@Param("topicIds") List<String> topicIds);
}
