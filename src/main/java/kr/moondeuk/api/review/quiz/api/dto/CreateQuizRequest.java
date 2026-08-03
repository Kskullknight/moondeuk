package kr.moondeuk.api.review.quiz.api.dto;

import io.swagger.v3.oas.annotations.media.Schema;

@Schema(description = "퀴즈 수동 추가 요청")
public record CreateQuizRequest(
        @Schema(description = "질문") String question,
        @Schema(description = "정답") String answer) {
}
