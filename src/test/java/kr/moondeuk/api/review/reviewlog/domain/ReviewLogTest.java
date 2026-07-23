package kr.moondeuk.api.review.reviewlog.domain;

import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

class ReviewLogTest {

    @Test
    void 연체된_뒤_풀면_overdueDays가_밀린_일수로_기록된다() {
        // given — 원래 due(7/20)로부터 3일 뒤(7/23)에 품
        Instant dueAtBefore = Instant.parse("2026-07-20T00:00:00Z");
        Instant reviewedAt = Instant.parse("2026-07-23T00:00:00Z");

        // when
        ReviewLog log = ReviewLog.of("quiz-1", Grade.GOOD, dueAtBefore, reviewedAt);

        // then
        assertThat(log.getId()).isNotBlank();
        assertThat(log.getQuizId()).isEqualTo("quiz-1");
        assertThat(log.getGrade()).isEqualTo(Grade.GOOD);
        assertThat(log.getOverdueDays()).isEqualTo(3);
        assertThat(log.getReviewedAt()).isEqualTo(reviewedAt);
    }

    @Test
    void 정시나_이르게_풀면_overdueDays는_0이다() {
        // given — 아직 due가 아닌(내일) 카드를 오늘 미리 풂
        Instant dueAtBefore = Instant.parse("2026-07-24T00:00:00Z");
        Instant reviewedAt = Instant.parse("2026-07-23T00:00:00Z");

        // when
        ReviewLog log = ReviewLog.of("quiz-1", Grade.EASY, dueAtBefore, reviewedAt);

        // then
        assertThat(log.getOverdueDays()).isZero();
    }
}
