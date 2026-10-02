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
 * FCM 알림 배너 발송 (DEV-592, 리마인더) — 데이터 메시지({@link FcmDataSender})와 달리
 * notification 블록을 실어 시스템이 배너를 띄운다. data.type 은 클라 딥링크 라우팅용,
 * channel_id "reminder" 는 AOS 가 만드는 리마인더 채널(DEV-594)과 맞춘다.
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

    @Override
    public boolean send(PushToken token, ReminderMessage message) {
        try {
            HttpResponse<String> response = client.post(Map.of("message", Map.of(
                    "token", token.token(),
                    "notification", Map.of("title", message.title(), "body", message.body()),
                    "android", Map.of(
                            "priority", "HIGH",
                            "notification", Map.of("channel_id", "reminder")),
                    "data", Map.of("type", message.deeplinkType())
            )));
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
