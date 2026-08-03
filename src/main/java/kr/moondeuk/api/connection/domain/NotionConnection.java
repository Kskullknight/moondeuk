package kr.moondeuk.api.connection.domain;

import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.Instant;
import java.util.UUID;

@Getter
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public class NotionConnection {

    private String id;
    private String memberId;
    private String workspaceId;
    private String workspaceName;
    private String botId;
    private String accessToken;
    private SyncStatus syncStatus;
    private Instant lastSyncedAt;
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
        connection.syncStatus = SyncStatus.NEVER_SYNCED;
        connection.createdAt = Instant.now();
        return connection;
    }

    // 저장소가 보관된 상태 그대로 되살린다.
    public static NotionConnection reconstitute(String id, String memberId, String workspaceId,
                                                String workspaceName, String botId, String accessToken,
                                                SyncStatus syncStatus, Instant lastSyncedAt,
                                                Instant createdAt) {
        NotionConnection connection = new NotionConnection();
        connection.id = id;
        connection.memberId = memberId;
        connection.workspaceId = workspaceId;
        connection.workspaceName = workspaceName;
        connection.botId = botId;
        connection.accessToken = accessToken;
        connection.syncStatus = syncStatus;
        connection.lastSyncedAt = lastSyncedAt;
        connection.createdAt = createdAt;
        return connection;
    }

    public void reconnect(String accessToken, String workspaceName, String botId) {
        this.accessToken = accessToken;
        this.workspaceName = workspaceName;
        this.botId = botId;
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

    public boolean isOwnedBy(String memberId) {
        return this.memberId.equals(memberId);
    }

    public boolean isSyncing() {
        return syncStatus == SyncStatus.IN_PROGRESS;
    }
}
