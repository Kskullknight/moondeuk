package kr.moondeuk.api.review.reviewcard.domain;

import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

class ReviewCardTest {

    @Test
    void 생성_시각의_소수초는_버려져_초_단위로_저장된다() {
        // given — MySQL TIMESTAMP(초 정밀도)가 소수초를 반올림해 dueAt이 미래가 되는 것을 막는다
        Instant nowWithMillis = Instant.parse("2026-07-22T00:00:00.700Z");

        // when
        ReviewCard card = ReviewCard.createFor("quiz-1", nowWithMillis);

        // then — 내림이므로 원래 시각보다 미래가 아니다
        assertThat(card.getDueAt()).isEqualTo(Instant.parse("2026-07-22T00:00:00Z"));
    }

    @Test
    void 복원_시에도_모든_시각의_소수초가_버려진다() {
        // given
        Instant fractionalDue = Instant.parse("2026-07-25T09:30:00.999Z");
        Instant fractionalReviewed = Instant.parse("2026-07-22T09:30:00.500Z");

        // when
        ReviewCard card = ReviewCard.reconstitute("quiz-1", 5.5, 4.2,
                ReviewCardState.REVIEW, fractionalDue, fractionalReviewed);

        // then
        assertThat(card.getDueAt()).isEqualTo(Instant.parse("2026-07-25T09:30:00Z"));
        assertThat(card.getLastReviewedAt()).isEqualTo(Instant.parse("2026-07-22T09:30:00Z"));
    }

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
