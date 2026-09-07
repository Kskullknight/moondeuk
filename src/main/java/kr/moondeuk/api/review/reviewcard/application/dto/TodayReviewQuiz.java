package kr.moondeuk.api.review.reviewcard.application.dto;

import kr.moondeuk.api.review.quiz.domain.SourceType;

import java.time.Instant;
import java.util.List;

// 오늘·내일 복습 대상 한 건(질문+정답+다음 복습일+출처). source* 는 출처 미기록 퀴즈면 null(DEV-373).
// choices(보기, 저장 순서)·gradedCount(누적 정답 횟수 — GOOD 만)는 복습 2단계 전환용(DEV-412) —
// 앱이 정답 2회 미만 카드를 객관식으로 낸다. 오답(AGAIN)은 세지 않는다(DEV-482).
public record TodayReviewQuiz(String quizId, String question, String answer, Instant dueAt,
                              String sourceName, SourceType sourceType, boolean example,
                              List<String> choices, long gradedCount) {
}
