package kr.moondeuk.api.review.api.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

public record GenerateFromNotionRequest(
        @Schema(description = "연동 ID(생략 시 단일 연동 자동 해석)")
        String connectionId,
        @Schema(description = "퀴즈를 생성할 노션 페이지 ID 목록", requiredMode = Schema.RequiredMode.REQUIRED)
        List<String> notionPageIds) {
}
