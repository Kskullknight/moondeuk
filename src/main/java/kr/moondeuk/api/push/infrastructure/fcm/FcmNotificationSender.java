package kr.moondeuk.api.push.infrastructure.fcm;

import kr.moondeuk.api.push.domain.PushToken;
import kr.moondeuk.api.push.domain.PushTokenKind;
import kr.moondeuk.api.push.reminder.application.ReminderSender;
import kr.moondeuk.api.push.reminder.domain.ReminderMessage;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.net.http.HttpResponse;
import java.util.Map;

/**
 * FCM 리마인더 발송 (DEV-592) — data-only 고우선순위 메시지로 title/body/type 을 싣고
 * **클라가 직접 배너를 그린다**(DEV-594). notification 블록을 쓰지 않는 이유: 시스템 자동
 * 알림은 앱 프로세스가 살아 있을 때 탭 인텐트의 extras 를 액티비티에 전달하지 않아
 * 딥링크가 유실된다(2026-10-02 실기기 실측 — "task brought to front"). 클라가
 * 명시적 PendingIntent 로 알림을 만들면 콜드·워밍 모두 전달이 보장된다.
 */
@Slf4j
@Component
public class FcmNotificationSender implements ReminderSender {

    private final FcmMessagingClient client;

    public FcmNotificationSender(FcmMessagingClient client) {
        this.client = client;
    }

    @Override
    public boolean supports(PushTokenKind kind) {
        return kind == PushTokenKind.FCM;
    }

    @Override
    public boolean ready() {
        return client.ready();
    }

    static Map<String, Object> message(PushToken token, ReminderMessage message) {
        Map<String, String> data = new java.util.HashMap<>(message.extras());
        data.put("type", message.deeplinkType());
        data.put("title", message.title());
        data.put("body", message.body());
        return Map.of("message", Map.of(
                "token", token.token(),
                "android", Map.of("priority", "HIGH"),
                "data", data));
    }

    @Override
    public boolean send(PushToken token, ReminderMessage message) {
        try {
            HttpResponse<String> response = client.post(message(token, message));
            if (response.statusCode() == 200) {
                return true;
            }
            if (response.statusCode() == 404 || response.body().contains("UNREGISTERED")) {
                return false;
            }
            throw new IllegalStateException(
                    "FCM 리마인더 발송 실패: status=" + response.statusCode() + " body=" + response.body());
        } catch (java.io.IOException | InterruptedException e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            throw new IllegalStateException("FCM 요청 실패", e);
        }
    }
}
