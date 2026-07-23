package kr.moondeuk.api.review.reviewcard.application.dto;

import java.time.Instant;

// 오늘·내일 복습 대상 한 건(질문+정답+다음 복습일).
public record TodayReviewQuiz(String quizId, String question, String answer, Instant dueAt) {
}
