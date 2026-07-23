package kr.moondeuk.api.review.reviewcard.domain;

// FSRS 카드 상태. 단기 학습 스텝을 끄고 날 단위로 운용하므로(ADR 0013) New 없이 3상태만 쓴다.
public enum ReviewCardState {
    LEARNING,
    REVIEW,
    RELEARNING
}
