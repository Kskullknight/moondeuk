package kr.moondeuk.api.push.reminder.application;

import kr.moondeuk.api.push.domain.PushToken;
import kr.moondeuk.api.push.domain.PushTokenKind;
import kr.moondeuk.api.push.reminder.domain.ReminderMessage;

/**
 * 리마인더 배달 수단 추상화 (DEV-592) — 무음 푸시({@code PushSender})와 달리 메시지 내용을 싣는다.
 * 미설정(키 없음) 구현은 {@link #ready()} false 로 스스로 빠진다.
 */
public interface ReminderSender {

    boolean supports(PushTokenKind kind);

    boolean ready();

    /** @return 무효 토큰(410 등)이면 false — 호출부가 토큰을 정리한다. 그 외 실패는 예외. */
    boolean send(PushToken token, ReminderMessage message);
}
