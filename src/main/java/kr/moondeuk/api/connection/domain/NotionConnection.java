package kr.moondeuk.api.connection.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "notion_connection",
        uniqueConstraints = @UniqueConstraint(columnNames = {"member_id", "workspace_id"}))
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class NotionConnection {

    @Id
    @Column(name = "connection_id")
    private String id;

    @Column(name = "member_id", nullable = false)
    private String memberId;

    @Column(name = "workspace_id", nullable = false)
    private String workspaceId;

    @Column(name = "workspace_name", nullable = false)
    private String workspaceName;

    @Column(name = "bot_id", nullable = false)
    private String botId;

    @Column(name = "access_token", nullable = false)
    private String accessToken;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private ConnectionStatus status;

    @Enumerated(EnumType.STRING)
    @Column(name = "sync_status", nullable = false)
    private SyncStatus syncStatus;

    @Column(name = "last_synced_at")
    private Instant lastSyncedAt;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    public static NotionConnection connect(String memberId, String workspaceId, String workspaceName,
                                           String botId, String accessToken) {
        NotionConnection connection = new NotionConnection();
        connection.id = UUID.randomUUID().toString();
        connection.memberId = memberId;
        connection.workspaceId = workspaceId;
        connection.workspaceName = workspaceName;
        connection.botId = botId;
        connection.accessToken = accessToken;
        connection.status = ConnectionStatus.ACTIVE;
        connection.syncStatus = SyncStatus.NEVER_SYNCED;
        connection.createdAt = Instant.now();
        return connection;
    }

    public void reconnect(String accessToken, String workspaceName, String botId) {
        this.accessToken = accessToken;
        this.workspaceName = workspaceName;
        this.botId = botId;
        this.status = ConnectionStatus.ACTIVE;
    }

    public void startSync() {
        this.syncStatus = SyncStatus.IN_PROGRESS;
    }

    public void completeSync() {
        this.syncStatus = SyncStatus.COMPLETED;
        this.lastSyncedAt = Instant.now();
    }

    public void failSync() {
        this.syncStatus = SyncStatus.FAILED;
    }

    public void revoke() {
        this.status = ConnectionStatus.REVOKED;
    }

    public boolean isOwnedBy(String memberId) {
        return this.memberId.equals(memberId);
    }

    public boolean isActive() {
        return status == ConnectionStatus.ACTIVE;
    }

    public boolean isSyncing() {
        return syncStatus == SyncStatus.IN_PROGRESS;
    }
}
