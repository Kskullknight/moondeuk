package kr.moondeuk.api.review.reviewcard.repository;

import java.time.Instant;
import java.util.List;

// 회원의 복습 카드 중 due가 [start, end) 창에 드는 것을 due 오름차순으로 조회한다.
// 활성 퀴즈이면서 살아있는(활성·미삭제) 폴더에 속한 카드만 대상.
public interface TodayReviewReader {

    List<TodayReviewRow> findDueBetween(String memberId, Instant startInclusive, Instant endExclusive);
}
