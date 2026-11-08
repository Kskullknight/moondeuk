package kr.moondeuk.api.push.infrastructure.fcm;

import kr.moondeuk.api.push.application.PushSendResult;
import kr.moondeuk.api.push.application.PushSender;
import kr.moondeuk.api.push.domain.PushToken;
import kr.moondeuk.api.push.domain.PushTokenKind;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.net.http.HttpResponse;
import java.util.Map;

/**
 * FCM 데이터 메시지 발송 (DEV-528, AOS) — 알림 배너 없이 앱만 깨운다.
 * 앱이 깨어나면 스스로 큐를 동기화하므로 페이로드는 type 만 싣는다.
 */
@Slf4j
@Component
public class FcmDataSender implements PushSender {

    private final FcmMessagingClient client;

    public FcmDataSender(FcmMessagingClient client) {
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
    public PushSendResult send(PushToken token) {
        try {
            HttpResponse<String> response = client.post(Map.of("message", Map.of(
                    "token", token.token(),
                    "android", Map.of("priority", "HIGH"),
                    "data", Map.of("type", "review_due")
            )));
            if (response.statusCode() == 200) {
                return PushSendResult.SENT;
            }
            // UNREGISTERED(404)·INVALID_ARGUMENT 의 잘못된 토큰 = 무효 토큰 — 정리 대상
            if (response.statusCode() == 404 || response.body().contains("UNREGISTERED")) {
                return PushSendResult.INVALID_TOKEN;
            }
            throw new IllegalStateException(
                    "FCM 발송 실패: status=" + response.statusCode() + " body=" + response.body());
        } catch (java.io.IOException | InterruptedException e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            throw new IllegalStateException("FCM 요청 실패", e);
        }
    }
}
