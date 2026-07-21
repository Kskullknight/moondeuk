package kr.moondeuk.api.connection.api.dto;

import kr.moondeuk.api.connection.domain.NotionConnection;

public record ConnectionResponse(
        String connectionId,
        String workspaceId,
        String workspaceName
) {

    public static ConnectionResponse from(NotionConnection connection) {
        return new ConnectionResponse(
                connection.getId(),
                connection.getWorkspaceId(),
                connection.getWorkspaceName());
    }
}
