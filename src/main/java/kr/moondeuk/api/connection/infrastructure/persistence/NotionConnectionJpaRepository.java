package kr.moondeuk.api.connection.infrastructure.persistence;

import kr.moondeuk.api.connection.domain.NotionConnection;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface NotionConnectionJpaRepository extends JpaRepository<NotionConnection, String> {

    Optional<NotionConnection> findByMemberIdAndWorkspaceId(String memberId, String workspaceId);

    List<NotionConnection> findAllByMemberId(String memberId);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            UPDATE NotionConnection c
            SET c.syncStatus = kr.moondeuk.api.connection.domain.SyncStatus.IN_PROGRESS
            WHERE c.id = :connectionId
              AND c.syncStatus <> kr.moondeuk.api.connection.domain.SyncStatus.IN_PROGRESS
            """)
    int markSyncing(@Param("connectionId") String connectionId);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            UPDATE NotionConnection c
            SET c.syncStatus = kr.moondeuk.api.connection.domain.SyncStatus.FAILED
            WHERE c.syncStatus = kr.moondeuk.api.connection.domain.SyncStatus.IN_PROGRESS
            """)
    int markAllSyncingAsFailed();
}
