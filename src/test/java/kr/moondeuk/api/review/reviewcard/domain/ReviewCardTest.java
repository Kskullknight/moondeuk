package kr.moondeuk.api.review.reviewcard.domain;

import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

class ReviewCardTest {

    @Test
    void 새_카드는_생성_즉시_복습_대상이며_학습_상태다() {
        // given
        String quizId = "quiz-1";
        Instant now = Instant.parse("2026-07-22T00:00:00Z");

        // when
        ReviewCard card = ReviewCard.createFor(quizId, now);

        // then
        assertThat(card.getQuizId()).isEqualTo(quizId);
        assertThat(card.getDueAt()).isEqualTo(now);              // 생성 즉시 due — 오늘부터 복습 대상
        assertThat(card.getState()).isEqualTo(ReviewCardState.LEARNING);
        assertThat(card.getStability()).isNull();                // 첫 복습 전까지 비어있음
        assertThat(card.getDifficulty()).isNull();
        assertThat(card.getLastReviewedAt()).isNull();
    }
}
