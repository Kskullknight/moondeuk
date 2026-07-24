package kr.moondeuk.api.connection.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;

interface NotionOauthStateJpaRepository extends JpaRepository<NotionOauthStateJpaEntity, String> {

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("DELETE FROM NotionOauthStateJpaEntity s WHERE s.expiresAt < :now")
    void deleteAllByExpiresAtBefore(@Param("now") Instant now);
}
