package kr.moondeuk.api.connection.api.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import kr.moondeuk.api.connection.application.dto.ConnectionSummary;
import kr.moondeuk.api.connection.domain.NotionConnection;
import kr.moondeuk.api.connection.domain.SyncStatus;

public record ConnectionResponse(
        @Schema(description = "연동 ID")
        String connectionId,
        @Schema(description = "노션 워크스페이스 ID")
        String workspaceId,
        @Schema(description = "노션 워크스페이스 이름")
        String workspaceName,
        @Schema(description = "캐시된(접근 허용된) 노션 페이지 수 — 동기화 완료 전에는 0")
        long pageCount,
        @Schema(description = "페이지 캐시 동기화 상태 — COMPLETED 가 아니면 pageCount 는 아직 확정되지 않은 값")
        SyncStatus syncStatus
) {

    public static ConnectionResponse from(ConnectionSummary summary) {
        NotionConnection connection = summary.connection();
        return new ConnectionResponse(
                connection.getId(),
                connection.getWorkspaceId(),
                connection.getWorkspaceName(),
                summary.pageCount(),
                connection.getSyncStatus());
    }
}
