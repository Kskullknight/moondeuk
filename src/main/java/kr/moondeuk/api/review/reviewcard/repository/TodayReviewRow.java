package kr.moondeuk.api.review.reviewcard.repository;

import java.time.Instant;

// "오늘·내일 풀 문제" 한 건: 복습 카드(due)와 그 퀴즈 내용(질문·정답)의 조인 결과.
public record TodayReviewRow(String quizId, String question, String answer, Instant dueAt) {
}
