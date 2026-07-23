package kr.moondeuk.api.review.api.dto;

import io.swagger.v3.oas.annotations.media.Schema;

@Schema(description = "퀴즈 폴더 수정 요청")
public record UpdateQuizFolderRequest(
        @Schema(description = "새 폴더 이름") String name) {
}
