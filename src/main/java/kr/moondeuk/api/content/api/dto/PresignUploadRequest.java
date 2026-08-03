package kr.moondeuk.api.content.api.dto;

import io.swagger.v3.oas.annotations.media.Schema;

public record PresignUploadRequest(
        @Schema(description = "원본 파일명(확장자로 형식 검증)", requiredMode = Schema.RequiredMode.REQUIRED)
        String fileName,
        @Schema(description = "업로드할 파일의 Content-Type(서명에 바인딩)", requiredMode = Schema.RequiredMode.REQUIRED)
        String contentType,
        @Schema(description = "업로드할 파일의 바이트 크기(한도 검증·서명에 바인딩)", requiredMode = Schema.RequiredMode.REQUIRED)
        Long fileSize) {
}
