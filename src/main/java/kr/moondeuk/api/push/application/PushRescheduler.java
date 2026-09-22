package kr.moondeuk.api.push.application;

/**
 * 큐 영향 지점(채점·생성 완료)이 호출하는 발사 예약 훅 (DEV-528).
 * 호출부 테스트는 no-op 구현으로 대체한다.
 */
public interface PushRescheduler {

    /** 다음 **미래** due 로 예약 갱신 — 미래 due 가 없으면 예약 삭제. */
    void reschedule(String memberId);

    /**
     * 즉시 발사 예약(1회성) — 생성 완료처럼 **지금 due 인 카드가 새로 생긴** 지점용.
     * 발사기가 다음 틱에 쏘고 미래 due 로 재예약하므로 반복 발사되지 않는다.
     */
    void scheduleImmediate(String memberId);
}
