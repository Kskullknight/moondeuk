package kr.moondeuk.api.review.reviewcard.api.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import kr.moondeuk.api.review.reviewcard.application.dto.TodayReviewQuiz;

import java.time.Instant;
import java.util.List;

@Schema(description = "오늘·내일 풀어야 하는 복습 카드 목록(due 오름차순)")
public record TodayReviewResponse(List<Quiz> quizzes) {

    public record Quiz(String quizId, String question, String answer, Instant dueAt) {
    }

    public static TodayReviewResponse from(List<TodayReviewQuiz> quizzes) {
        return new TodayReviewResponse(quizzes.stream()
                .map(q -> new Quiz(q.quizId(), q.question(), q.answer(), q.dueAt()))
                .toList());
    }
}
