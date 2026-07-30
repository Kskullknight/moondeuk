package kr.moondeuk.api.connection.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface NotionPageJpaRepository extends JpaRepository<NotionPageJpaEntity, String> {

    List<NotionPageJpaEntity> findAllByConnectionId(String connectionId);

    Optional<NotionPageJpaEntity> findByConnectionIdAndNotionPageId(String connectionId, String notionPageId);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("DELETE FROM NotionPageJpaEntity p WHERE p.connectionId = :connectionId")
    void deleteAllByConnectionId(@Param("connectionId") String connectionId);
}
