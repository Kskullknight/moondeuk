package kr.moondeuk.api.review.reviewcard.domain;

import kr.moondeuk.api.review.reviewlog.domain.Grade;

import java.time.Instant;

// 복습 카드의 다음 일정을 계산하는 포트. 구현(FSRS)은 도메인 밖에 두어 라이브러리 결합을 격리한다(ADR 0012).
public interface ReviewScheduler {

    // 카드를 grade로 채점해 갱신된 카드(다음 due·상태값·복습시각)를 돌려준다. 카드는 변경하지 않는다.
    ReviewCard review(ReviewCard card, Grade grade, Instant now);
}
