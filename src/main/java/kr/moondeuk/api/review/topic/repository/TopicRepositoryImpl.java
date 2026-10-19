package kr.moondeuk.api.review.topic.repository;

import kr.moondeuk.api.review.topic.domain.Topic;
import kr.moondeuk.api.review.topic.domain.TopicRepository;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
public class TopicRepositoryImpl implements TopicRepository {

    private final TopicJpaRepository jpa;

    public TopicRepositoryImpl(TopicJpaRepository jpa) {
        this.jpa = jpa;
    }

    @Override
    public List<Topic> saveAll(List<Topic> topics) {
        jpa.saveAll(topics.stream().map(TopicJpaEntity::from).toList());
        return topics;
    }

    @Override
    public List<Topic> findAllByFolderId(String folderId) {
        return jpa.findAllByFolderIdOrderByFileIdAscSeqAsc(folderId).stream().map(TopicJpaEntity::toTopic).toList();
    }

    @Override
    public List<String> findIdsByFolderIdIn(List<String> folderIds) {
        return folderIds.isEmpty() ? List.of() : jpa.findIdsByFolderIdIn(folderIds);
    }

    @Override
    public void deleteAllByFolderIdIn(List<String> folderIds) {
        if (!folderIds.isEmpty()) {
            jpa.deleteAllByFolderIdIn(folderIds);
        }
    }
}
