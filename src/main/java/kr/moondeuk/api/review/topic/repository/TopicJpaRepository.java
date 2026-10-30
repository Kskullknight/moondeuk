package kr.moondeuk.api.review.topic.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;

interface TopicJpaRepository extends JpaRepository<TopicJpaEntity, String> {

    List<TopicJpaEntity> findAllByFolderIdOrderByFileIdAscSeqAsc(String folderId);

    @Query("SELECT t.id FROM TopicJpaEntity t WHERE t.folderId IN :folderIds")
    List<String> findIdsByFolderIdIn(@Param("folderIds") List<String> folderIds);

    @Modifying
    @Query("DELETE FROM TopicJpaEntity t WHERE t.folderId IN :folderIds")
    void deleteAllByFolderIdIn(@Param("folderIds") List<String> folderIds);
}
