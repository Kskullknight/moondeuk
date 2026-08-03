package kr.moondeuk.api.review.quiz.api.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import kr.moondeuk.api.review.quiz.application.dto.QuizDetail;
import kr.moondeuk.api.review.quiz.domain.Quiz;
import kr.moondeuk.api.review.quiz.domain.SourceType;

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
        @Schema(description = "마지막 수정 시각") Instant updatedAt,
        @Schema(description = "마지막으로 채점한 시각. 아직 복습한 적이 없으면 null", nullable = true)
        Instant lastReviewedAt,
        @Schema(description = "다음 복습 예정 시각(FSRS 계산값). 복습 카드가 없으면 null", nullable = true)
        Instant dueAt,
        @Schema(description = "생성 원본 소스 이름(노션 페이지 제목/파일명, 생성 시점 스냅샷). 출처 미기록 퀴즈는 null",
                nullable = true)
        String sourceName,
        @Schema(description = "생성 원본 소스 종류(NOTION/FILE). 출처 미기록 퀴즈는 null", nullable = true)
        SourceType sourceType) {

    public static QuizResponse from(QuizDetail detail) {
        Quiz quiz = detail.quiz();
        return new QuizResponse(quiz.getId(), quiz.getQuestion(), quiz.getAnswer(),
                quiz.getChoices(), quiz.isActive(), quiz.getUpdatedAt(),
                detail.lastReviewedAt(), detail.dueAt(),
                quiz.getSourceName(), quiz.getSourceType());
    }
}
