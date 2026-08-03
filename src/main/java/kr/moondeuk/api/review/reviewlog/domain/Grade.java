package kr.moondeuk.api.review.reviewlog.domain;

// 사용자가 카드를 풀고 회상 성공도를 스스로 매기는 4단계 입력값(FSRS Rating과 동일).
// 사용자가 말하는 "난이도 4가지"가 이것이다. review_card.difficulty(알고리즘 산출물)와 혼동 금지.
public enum Grade {
    AGAIN,
    HARD,
    GOOD,
    EASY
}
