package kr.moondeuk.api.review.generation.api.dto;

import io.swagger.v3.oas.annotations.media.Schema;

public record RegenerationStartedResponse(
        @Schema(description = "재생성 잡 ID — GET /api/reviews/jobs/{jobId} 로 진행을 폴링한다")
        String jobId,
        @Schema(description = "재생성 대상 폴더 ID(리포트의 폴더)")
        String folderId) {
}
