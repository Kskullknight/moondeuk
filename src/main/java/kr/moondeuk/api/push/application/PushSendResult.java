package kr.moondeuk.api.push.application;

/**
 * 복습 due 푸시 1건의 발송 결과 — 계측이 "실제로 보냈는지"를 구분할 수 있어야 해서 boolean 대신 쓴다.
 * 그 외 실패는 예외로 던진다.
 */
public enum PushSendResult {
    /** 푸시 제공자가 수락했다. 기기 도달까지 보장하지는 않는다. */
    SENT,
    /** 발사기 재검증과 발송 사이에 채점돼 보낼 카드가 없어 호출하지 않았다. 토큰은 유지한다. */
    SKIPPED,
    /** 만료·앱 삭제 등 무효 토큰 — 호출부가 정리한다. */
    INVALID_TOKEN
}
