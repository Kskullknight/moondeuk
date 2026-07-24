package kr.moondeuk.api.review.quiz.api.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import kr.moondeuk.api.review.quiz.domain.Quiz;

import java.time.Instant;
import java.util.List;

@Schema(description = "퀴즈 단건 응답")
public record QuizResponse(
        @Schema(description = "퀴즈 ID") String quizId,
        @Schema(description = "질문") String question,
        @Schema(description = "정답. 객관식 보기(choices) 중 하나와 동일한 정답 텍스트") String answer,
        @Schema(description = "객관식 보기(생성 순서). 정답은 answer 와 일치하는 보기. 보기 없는 퀴즈는 빈 배열")
        List<String> choices,
        @Schema(description = "활성 여부") boolean active,
        @Schema(description = "마지막 수정 시각") Instant updatedAt) {

    public static QuizResponse from(Quiz quiz) {
        return new QuizResponse(quiz.getId(), quiz.getQuestion(), quiz.getAnswer(),
                quiz.getChoices(), quiz.isActive(), quiz.getUpdatedAt());
    }
}
