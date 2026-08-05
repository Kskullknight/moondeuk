package kr.moondeuk.api.review.reviewcard.repository;

import kr.moondeuk.api.review.quiz.domain.SourceType;

import java.time.Instant;

// "오늘·내일 풀 문제" 한 건: 복습 카드(due)와 그 퀴즈 내용(질문·정답·출처)의 조인 결과.
// source* 는 V18 이전 퀴즈면 null(DEV-373).
public record TodayReviewRow(String quizId, String question, String answer, Instant dueAt,
                             String sourceName, SourceType sourceType, boolean example) {
}
