package kr.moondeuk.api.review.reviewcard.repository;

// 퀴즈별 누적 채점 횟수(review_log 행 수) 투영 — 복습 2단계 전환 판정 입력(DEV-412).
public record QuizGradedCountRow(String quizId, long gradedCount) {
}
