package kr.moondeuk.api.review.reviewcard.repository;

// 퀴즈별 누적 정답 횟수(review_log 중 GOOD 행 수) 투영 — 복습 2단계 전환 판정 입력(DEV-412·DEV-482).
public record QuizGradedCountRow(String quizId, long gradedCount) {
}
