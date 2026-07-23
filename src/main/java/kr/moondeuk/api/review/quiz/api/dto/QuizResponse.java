package kr.moondeuk.api.review.quiz.api.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import kr.moondeuk.api.review.quiz.domain.Quiz;

import java.time.Instant;

@Schema(description = "퀴즈 단건 응답")
public record QuizResponse(
        @Schema(description = "퀴즈 ID") String quizId,
        @Schema(description = "질문") String question,
        @Schema(description = "정답") String answer,
        @Schema(description = "활성 여부") boolean active,
        @Schema(description = "마지막 수정 시각") Instant updatedAt) {

    public static QuizResponse from(Quiz quiz) {
        return new QuizResponse(quiz.getId(), quiz.getQuestion(), quiz.getAnswer(),
                quiz.isActive(), quiz.getUpdatedAt());
    }
}
