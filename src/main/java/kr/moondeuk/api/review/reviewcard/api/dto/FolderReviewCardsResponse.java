package kr.moondeuk.api.review.reviewcard.api.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import kr.moondeuk.api.review.reviewcard.application.dto.TodayReviewQuiz;

import java.time.Instant;
import java.util.List;

@Schema(description = "선택 폴더들의 due 도래 복습 카드 목록(due 오름차순, 연체 포함)")
public record FolderReviewCardsResponse(List<Quiz> quizzes) {

    public record Quiz(String quizId, String question, String answer, Instant dueAt) {
    }

    public static FolderReviewCardsResponse from(List<TodayReviewQuiz> quizzes) {
        return new FolderReviewCardsResponse(quizzes.stream()
                .map(q -> new Quiz(q.quizId(), q.question(), q.answer(), q.dueAt()))
                .toList());
    }
}
