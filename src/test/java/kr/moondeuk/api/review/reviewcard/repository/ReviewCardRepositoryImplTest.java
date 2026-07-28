package kr.moondeuk.api.review.reviewcard.repository;

import kr.moondeuk.api.review.reviewcard.domain.ReviewCard;
import kr.moondeuk.api.review.reviewcard.domain.ReviewCardState;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jpa.test.autoconfigure.TestEntityManager;
import kr.moondeuk.api.support.AbstractPersistenceTest;

import java.time.Instant;
import java.time.temporal.ChronoUnit;

import static org.assertj.core.api.Assertions.assertThat;

class ReviewCardRepositoryImplTest extends AbstractPersistenceTest {

    @Autowired
    ReviewCardRepository repository;

    @Autowired
    TestEntityManager entityManager;

    @Test
    void 새_카드를_저장하고_quizId로_복원한다() {
        // given
        Instant now = Instant.parse("2026-07-22T00:00:00Z");

        // when
        repository.save(ReviewCard.createFor("quiz-1", now));
        ReviewCard found = repository.findByQuizId("quiz-1").orElseThrow();

        // then
        assertThat(found.getQuizId()).isEqualTo("quiz-1");
        assertThat(found.getState()).isEqualTo(ReviewCardState.LEARNING);
        assertThat(found.getDueAt()).isEqualTo(now);
        assertThat(found.getStability()).isNull();
        assertThat(found.getDifficulty()).isNull();
        assertThat(found.getLastReviewedAt()).isNull();
    }

    @Test
    void 소수초가_있는_시각으로_저장해도_메모리_값과_복원_값이_같다() {
        // given — due_at 컬럼은 초 정밀도라 소수초가 남아 있으면 MySQL이 반올림해 값이 어긋난다
        ReviewCard card = ReviewCard.createFor("quiz-frac", Instant.parse("2026-07-22T00:00:00.700Z"));

        // when — 1차 캐시가 아닌 실제 DB 저장값을 읽도록 flush 후 컨텍스트를 비운다
        repository.save(card);
        entityManager.flush();
        entityManager.clear();
        ReviewCard found = repository.findByQuizId("quiz-frac").orElseThrow();

        // then
        assertThat(found.getDueAt()).isEqualTo(card.getDueAt());
    }

    @Test
    void 채점된_카드를_같은_quizId로_다시_저장하면_FSRS_상태값이_갱신된다() {
        // given
        Instant now = Instant.parse("2026-07-22T00:00:00Z");
        repository.save(ReviewCard.createFor("quiz-1", now));
        ReviewCard reviewed = ReviewCard.reconstitute("quiz-1", 5.5, 4.2,
                ReviewCardState.REVIEW, now.plus(3, ChronoUnit.DAYS), now);

        // when
        repository.save(reviewed);
        ReviewCard found = repository.findByQuizId("quiz-1").orElseThrow();

        // then
        assertThat(found.getStability()).isEqualTo(5.5);
        assertThat(found.getDifficulty()).isEqualTo(4.2);
        assertThat(found.getState()).isEqualTo(ReviewCardState.REVIEW);
        assertThat(found.getDueAt()).isEqualTo(now.plus(3, ChronoUnit.DAYS));
        assertThat(found.getLastReviewedAt()).isEqualTo(now);
    }
}
