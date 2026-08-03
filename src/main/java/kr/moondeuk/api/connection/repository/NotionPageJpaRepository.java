package kr.moondeuk.api.connection.repository;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;

public interface NotionPageJpaRepository extends JpaRepository<NotionPageJpaEntity, String> {

    Page<NotionPageJpaEntity> findAllByConnectionId(String connectionId, Pageable pageable);

    Optional<NotionPageJpaEntity> findByConnectionIdAndNotionPageId(String connectionId, String notionPageId);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("DELETE FROM NotionPageJpaEntity p WHERE p.connectionId = :connectionId")
    void deleteAllByConnectionId(@Param("connectionId") String connectionId);
}
