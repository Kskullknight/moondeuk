package kr.moondeuk.api.review.quiz.application.dto;

import kr.moondeuk.api.review.quiz.domain.Quiz;
import kr.moondeuk.api.review.reviewcard.domain.ReviewCard;

import java.time.Instant;

// 퀴즈 + 복습 스케줄 — 복습 카드가 없으면(=아직 복습 대상이 아니면) 두 시각 모두 null
public record QuizDetail(Quiz quiz, Instant lastReviewedAt, Instant dueAt) {

    public static QuizDetail of(Quiz quiz, ReviewCard card) {
        if (card == null) {
            return new QuizDetail(quiz, null, null);
        }
        return new QuizDetail(quiz, card.getLastReviewedAt(), card.getDueAt());
    }
}
