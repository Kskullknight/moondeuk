package kr.moondeuk.api.review.reviewcard.domain;

import lombok.Getter;

import java.time.Instant;
import java.time.temporal.ChronoUnit;

// 하나의 Quiz에 1:1로 붙는 FSRS 복습 스케줄 상태(quizId를 그대로 식별자로 쓴다).
// stability·difficulty는 첫 복습 전까지 비어있다.
@Getter
public class ReviewCard {

    String quizId;
    Double stability;
    Double difficulty;
    ReviewCardState state;
    Instant dueAt;
    Instant lastReviewedAt;

    ReviewCard(String quizId, Double stability, Double difficulty, ReviewCardState state,
               Instant dueAt, Instant lastReviewedAt) {
        this.quizId = quizId;
        this.stability = stability;
        this.difficulty = difficulty;
        this.state = state;
        // 날 단위 스케줄러(ADR 0013)라 초 이하 정밀도는 의미가 없고, 소수초를 남겨두면
        // 초 정밀도 컬럼에 저장될 때 MySQL이 반올림해 dueAt이 실제보다 미래가 될 수 있다
        // (생성 직후 채점이 DEV-253 재채점 거부에 걸리는 원인) — 모든 생성 경로에서 버린다.
        this.dueAt = truncateToSeconds(dueAt);
        this.lastReviewedAt = truncateToSeconds(lastReviewedAt);
    }

    private static Instant truncateToSeconds(Instant instant) {
        return instant == null ? null : instant.truncatedTo(ChronoUnit.SECONDS);
    }

    // 새 카드: 생성 즉시 due(오늘부터 복습 대상), LEARNING 상태로 시작한다.
    public static ReviewCard createFor(String quizId, Instant now) {
        return new ReviewCard(quizId, null, null, ReviewCardState.LEARNING, now, null);
    }

    // 저장소·스케줄러가 계산한 상태로부터 카드를 되살린다.
    public static ReviewCard reconstitute(String quizId, Double stability, Double difficulty,
                                          ReviewCardState state, Instant dueAt, Instant lastReviewedAt) {
        return new ReviewCard(quizId, stability, difficulty, state, dueAt, lastReviewedAt);
    }
}
