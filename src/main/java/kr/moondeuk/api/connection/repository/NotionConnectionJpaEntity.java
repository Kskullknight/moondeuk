package kr.moondeuk.api.connection.repository;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import kr.moondeuk.api.connection.domain.NotionConnection;
import kr.moondeuk.api.connection.domain.SyncStatus;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.Instant;

@Entity
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@Table(name = "notion_connection",
        uniqueConstraints = @UniqueConstraint(columnNames = {"member_id", "workspace_id"}))
public class NotionConnectionJpaEntity {

    @Id
    @Getter
    @Column(name = "id")
    String id;

    @Column(name = "member_id", nullable = false)
    String memberId;

    @Column(name = "access_token", nullable = false)
    String accessToken;

    @Column(name = "workspace_id", nullable = false)
    String workspaceId;

    @Column(name = "workspace_name", nullable = false)
    String workspaceName;

    @Column(name = "bot_id", nullable = false)
    String botId;

    @Column(name = "created_at", nullable = false, updatable = false)
    Instant createdAt;

    @Enumerated(EnumType.STRING)
    @Column(name = "sync_status", nullable = false)
    SyncStatus syncStatus;

    @Column(name = "last_synced_at")
    Instant lastSyncedAt;

    NotionConnectionJpaEntity(String id, String memberId, String workspaceId, String workspaceName,
                              String botId, String accessToken,
                              SyncStatus syncStatus, Instant lastSyncedAt, Instant createdAt) {
        this.id = id;
        this.memberId = memberId;
        this.workspaceId = workspaceId;
        this.workspaceName = workspaceName;
        this.botId = botId;
        this.accessToken = accessToken;
        this.syncStatus = syncStatus;
        this.lastSyncedAt = lastSyncedAt;
        this.createdAt = createdAt;
    }

    static NotionConnectionJpaEntity from(NotionConnection connection) {
        return new NotionConnectionJpaEntity(
                connection.getId(),
                connection.getMemberId(),
                connection.getWorkspaceId(),
                connection.getWorkspaceName(),
                connection.getBotId(),
                connection.getAccessToken(),
                connection.getSyncStatus(),
                connection.getLastSyncedAt(),
                connection.getCreatedAt()
        );
    }

    NotionConnection toNotionConnection() {
        return NotionConnection.reconstitute(id, memberId, workspaceId, workspaceName, botId, accessToken,
                syncStatus, lastSyncedAt, createdAt
        );
    }
}
