package kr.moondeuk.api.review.reviewcard.application.dto;

import kr.moondeuk.api.review.quiz.domain.SourceType;

import java.time.Instant;

// 오늘·내일 복습 대상 한 건(질문+정답+다음 복습일+출처). source* 는 출처 미기록 퀴즈면 null(DEV-373).
public record TodayReviewQuiz(String quizId, String question, String answer, Instant dueAt,
                              String sourceName, SourceType sourceType, boolean example) {
}
