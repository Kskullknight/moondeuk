package kr.moondeuk.api.review.quiz.api.dto;

import io.swagger.v3.oas.annotations.media.Schema;

@Schema(description = "퀴즈 수정 요청 — question과 answer 중 최소 하나는 포함해야 한다")
public record UpdateQuizRequest(
        @Schema(description = "수정할 질문 (미포함 시 유지)") String question,
        @Schema(description = "수정할 정답 (미포함 시 유지)") String answer) {
}
