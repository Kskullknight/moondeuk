package kr.moondeuk.api.connection.api.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import kr.moondeuk.api.connection.domain.NotionConnection;

public record ConnectionResponse(
        @Schema(description = "연동 ID")
        String connectionId,
        @Schema(description = "노션 워크스페이스 ID")
        String workspaceId,
        @Schema(description = "노션 워크스페이스 이름")
        String workspaceName
) {

    public static ConnectionResponse from(NotionConnection connection) {
        return new ConnectionResponse(
                connection.getId(),
                connection.getWorkspaceId(),
                connection.getWorkspaceName());
    }
}
