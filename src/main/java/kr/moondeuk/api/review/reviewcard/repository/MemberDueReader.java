package kr.moondeuk.api.review.reviewcard.repository;

import java.time.Instant;
import java.util.Optional;

/** 푸시 발사 예약(DEV-528)용 멤버 단위 due 조회 — 활성·소유 필터는 오늘 큐와 동일. */
public interface MemberDueReader {

    /** 가장 이른 미래 due — 다음 발사 예약 시각. 미래 카드가 없으면 empty. */
    Optional<Instant> nextDueAfter(String memberId, Instant now);

    /** 지금 풀 카드가 실제로 있는지 — 발사 직전 재검증(빈 푸시 방지). */
    boolean hasDueAt(String memberId, Instant now);
}
