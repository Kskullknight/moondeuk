package kr.moondeuk.api.push.reminder.repository;

import java.time.Instant;
import java.util.List;

/**
 * 리마인더 대상 세그먼트 조회 (DEV-592).
 * 공통 전제: 탈퇴 아님 + 알림 가능 토큰(APNS_ALERT·FCM) 보유 + 수신 설정 ON — 쿼리가 선필터한다.
 */
public interface ReminderSegmentReader {

    /** 가입이 [dayStart, dayEnd) 구간이고 예시 아닌 폴더가 0개(=퀴즈 미생성)이며 미발송인 멤버. */
    List<String> findSignupTargets(Instant dayStart, Instant dayEnd);

    /** 마지막 복습이 [dayStart, dayEnd) 구간인 멤버 + 현재 due 개수. 발송 이력 판정은 호출부가 한다. */
    List<LapsedReviewer> findLapsedReviewers(Instant dayStart, Instant dayEnd, Instant now);

    /** 브로드캐스트(DEV-619) 대상 — 공통 전제만 적용한 전 회원. 발송 이력 판정은 호출부가 한다. */
    List<String> findBroadcastTargets();

    record LapsedReviewer(String memberId, long dueCount, Instant lastReviewedAt) {
    }
}
