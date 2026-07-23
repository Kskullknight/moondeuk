package kr.moondeuk.api.review.generation.api.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

public record GenerateReviewRequest(
        @Schema(description = "퀴즈를 생성할 콘텐츠(파일) ID 목록", requiredMode = Schema.RequiredMode.REQUIRED)
        List<String> fileIds) {
}
