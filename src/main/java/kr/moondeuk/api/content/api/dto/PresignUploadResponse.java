package kr.moondeuk.api.content.api.dto;

import io.swagger.v3.oas.annotations.media.Schema;

public record PresignUploadResponse(
        @Schema(description = "발급된 콘텐츠 ID — complete 호출 시 그대로 전달")
        String contentId,
        @Schema(description = "이 URL로 파일 바이트를 PUT (Content-Type 헤더 일치 필요)")
        String uploadUrl,
        @Schema(description = "URL 만료까지 남은 초")
        long expiresInSeconds) {
}
