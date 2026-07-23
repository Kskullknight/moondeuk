package kr.moondeuk.api.review.reviewcard.infrastructure.fsrs;

import kr.moondeuk.api.review.reviewlog.domain.Grade;
import kr.moondeuk.api.review.reviewcard.domain.ReviewCard;
import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

class FsrsReviewSchedulerTest {

    private final FsrsReviewScheduler scheduler = new FsrsReviewScheduler();

    @Test
    void 새_카드를_채점하면_다음_복습일이_미래로_잡히고_복습시각과_상태값이_기록된다() {
        // given
        Instant now = Instant.parse("2026-07-22T00:00:00Z");
        ReviewCard newCard = ReviewCard.createFor("quiz-1", now);

        // when
        ReviewCard reviewed = scheduler.review(newCard, Grade.GOOD, now);

        // then
        assertThat(reviewed.getQuizId()).isEqualTo("quiz-1");     // 식별자는 유지
        assertThat(reviewed.getDueAt()).isAfter(now);             // 다음 복습일은 미래
        assertThat(reviewed.getLastReviewedAt()).isEqualTo(now);  // 방금 푼 시각 기록
        assertThat(reviewed.getStability()).isNotNull();          // FSRS가 상태값을 채운다
        assertThat(reviewed.getDifficulty()).isNotNull();
    }

    @Test
    void 어려운_등급일수록_다음_복습일이_더_이르다() {
        // given
        Instant now = Instant.parse("2026-07-22T00:00:00Z");

        // when — 같은 새 카드를 각 등급으로 채점해 다음 복습일을 비교
        Instant again = scheduler.review(ReviewCard.createFor("q", now), Grade.AGAIN, now).getDueAt();
        Instant hard = scheduler.review(ReviewCard.createFor("q", now), Grade.HARD, now).getDueAt();
        Instant good = scheduler.review(ReviewCard.createFor("q", now), Grade.GOOD, now).getDueAt();
        Instant easy = scheduler.review(ReviewCard.createFor("q", now), Grade.EASY, now).getDueAt();

        // then — 어려울수록(AGAIN) 더 빨리 다시 본다
        assertThat(again).isBeforeOrEqualTo(hard);
        assertThat(hard).isBeforeOrEqualTo(good);
        assertThat(good).isBeforeOrEqualTo(easy);
        assertThat(again).isBefore(easy);
    }
}
