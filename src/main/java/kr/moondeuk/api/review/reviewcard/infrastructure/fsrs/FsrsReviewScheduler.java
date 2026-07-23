package kr.moondeuk.api.review.reviewcard.infrastructure.fsrs;

import io.github.openspacedrepetition.Card;
import io.github.openspacedrepetition.CardAndReviewLog;
import io.github.openspacedrepetition.Rating;
import io.github.openspacedrepetition.Scheduler;
import io.github.openspacedrepetition.State;
import kr.moondeuk.api.review.reviewlog.domain.Grade;
import kr.moondeuk.api.review.reviewcard.domain.ReviewCard;
import kr.moondeuk.api.review.reviewcard.domain.ReviewCardState;
import kr.moondeuk.api.review.reviewcard.domain.ReviewScheduler;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;

// FSRS-6 공식 라이브러리 래퍼. 우리 ReviewCard ↔ FSRS Card 매핑만 담당한다.
// 단기 학습 스텝을 비워(날 단위, ADR 0013) 카드가 첫 채점에 바로 REVIEW로 졸업하도록 한다.
@Component
public class FsrsReviewScheduler implements ReviewScheduler {

    private static final int UNUSED_CARD_ID = 0; // 식별은 quizId로 하므로 FSRS cardId는 쓰지 않는다.

    private final Scheduler scheduler = Scheduler.builder()
            .learningSteps(new Duration[0])
            .relearningSteps(new Duration[0])
            .enableFuzzing(false)
            .build();

    @Override
    public ReviewCard review(ReviewCard card, Grade grade, Instant now) {
        Card fsrsCard = toFsrsCard(card);
        CardAndReviewLog result = scheduler.reviewCard(fsrsCard, toRating(grade), now);
        Card updated = result.card();
        return ReviewCard.reconstitute(
                card.getQuizId(),
                updated.getStability(),
                updated.getDifficulty(),
                toDomainState(updated.getState()),
                updated.getDue(),
                updated.getLastReview()
        );
    }

    private Card toFsrsCard(ReviewCard card) {
        State state = State.valueOf(card.getState().name());
        return Card.builder()
                .cardId(UNUSED_CARD_ID)
                .state(state)
                .step(state == State.REVIEW ? null : 0)
                .stability(card.getStability())
                .difficulty(card.getDifficulty())
                .due(card.getDueAt())
                .lastReview(card.getLastReviewedAt())
                .build();
    }

    private Rating toRating(Grade grade) {
        return Rating.valueOf(grade.name());
    }

    private ReviewCardState toDomainState(State state) {
        return ReviewCardState.valueOf(state.name());
    }
}
