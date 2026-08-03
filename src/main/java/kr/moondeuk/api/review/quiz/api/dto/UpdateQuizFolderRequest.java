package kr.moondeuk.api.review.quiz.api.dto;

import io.swagger.v3.oas.annotations.media.Schema;

@Schema(description = "퀴즈 폴더 수정 요청 — name과 active 중 최소 하나는 포함해야 한다")
public record UpdateQuizFolderRequest(
        @Schema(description = "새 폴더 이름 (미포함 시 유지)") String name,
        @Schema(description = "활성 여부 — 하위 퀴즈 전체에 전파되어 복습 대기열 포함/제외 (미포함 시 유지)") Boolean active) {
}
