package kr.moondeuk.api.content.api.dto;

import io.swagger.v3.oas.annotations.media.Schema;

public record UploadNotionRequest(
        @Schema(description = "노션 연동 ID", requiredMode = Schema.RequiredMode.REQUIRED)
        String connectionId,
        @Schema(description = "업로드할 노션 페이지 ID", requiredMode = Schema.RequiredMode.REQUIRED)
        String notionPageId) {
}
