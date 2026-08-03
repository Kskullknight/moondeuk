package kr.moondeuk.api.connection.infrastructure.notion;

public record NotionWorkspaceInfo(String accessToken, String workspaceId, String workspaceName, String botId) {
}
