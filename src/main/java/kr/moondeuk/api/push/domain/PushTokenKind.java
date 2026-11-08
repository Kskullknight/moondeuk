package kr.moondeuk.api.push.domain;

/**
 * 푸시 토큰 용도 — 플랫폼별 배달 방식이 다르다 (DEV-528, DEV-592).
 * <ul>
 *   <li>{@link #LA_START}: iOS push-to-start Live Activity 토큰 (잠금화면 위젯 직접 시작, iOS 17.2+)</li>
 *   <li>{@link #LA_RESTART}: 같은 push-to-start 토큰을 2.0 이상 앱이 등록한 것. 슬롯 재시작 푸시 대상이며 1.x 와 구분한다</li>
 *   <li>{@link #FCM}: AOS FCM 토큰 (데이터 메시지=조용히 앱을 깨워 큐 동기화 / 리마인더=알림 배너)</li>
 *   <li>{@link #APNS_ALERT}: iOS 알림 배너용 APNs 디바이스 토큰 (리마인더, DEV-592)</li>
 * </ul>
 */
public enum PushTokenKind {
    LA_START, LA_RESTART, FCM, APNS_ALERT
}
