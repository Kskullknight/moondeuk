package kr.moondeuk.api.push.application;

import kr.moondeuk.api.push.domain.PushToken;
import kr.moondeuk.api.push.domain.PushTokenKind;

/**
 * 배달 수단 추상화 (DEV-528) — kind 별 구현(APNs push-to-start / FCM 데이터 메시지).
 * 미설정(키 없음) 구현은 {@link #ready()} false 로 스스로 빠진다(dev 환경 안전).
 */
public interface PushSender {

    boolean supports(PushTokenKind kind);

    boolean ready();

    /** @return 발송 결과 — {@link PushSendResult#INVALID_TOKEN}이면 호출부가 토큰을 정리한다. 그 외 실패는 예외. */
    PushSendResult send(PushToken token);
}
