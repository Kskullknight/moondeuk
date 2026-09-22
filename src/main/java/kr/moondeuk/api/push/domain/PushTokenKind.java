package kr.moondeuk.api.push.domain;

/**
 * 푸시 토큰 용도 — 플랫폼별 배달 방식이 다르다 (DEV-528).
 * <ul>
 *   <li>{@link #LA_START}: iOS push-to-start Live Activity 토큰 (잠금화면 위젯 직접 시작, iOS 17.2+)</li>
 *   <li>{@link #FCM}: AOS FCM 데이터 메시지 토큰 (조용히 앱을 깨워 큐 동기화·FGS 재기동)</li>
 * </ul>
 */
public enum PushTokenKind {
    LA_START, FCM
}
