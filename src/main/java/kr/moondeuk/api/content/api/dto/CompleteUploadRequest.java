package kr.moondeuk.api.content.api.dto;

import io.swagger.v3.oas.annotations.media.Schema;

public record CompleteUploadRequest(
        @Schema(description = "presign 때와 동일한 원본 파일명", requiredMode = Schema.RequiredMode.REQUIRED)
        String fileName) {
}
