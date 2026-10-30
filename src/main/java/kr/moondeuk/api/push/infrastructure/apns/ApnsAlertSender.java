package kr.moondeuk.api.push.infrastructure.apns;

import com.fasterxml.jackson.databind.ObjectMapper;
import kr.moondeuk.api.push.domain.PushToken;
import kr.moondeuk.api.push.domain.PushTokenKind;
import kr.moondeuk.api.push.reminder.application.ReminderSender;
import kr.moondeuk.api.push.reminder.domain.ReminderMessage;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Map;

/**
 * APNs 알림 배너 발송 (DEV-592, 리마인더) — Live Activity 와 달리 토픽이 번들 ID 그대로이고
 * push-type 이 alert 다. 커스텀 키 type 은 클라 딥링크 라우팅용.
 */
@Slf4j
@Component
public class ApnsAlertSender implements ReminderSender {

    private final ApnsJwtSigner jwtSigner;
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final HttpClient httpClient = HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_2)
            .build();

    private final String topic;
    private final String host;
    private final boolean configured;

    public ApnsAlertSender(@Value("${app.push.apns.key:}") String keyP8,
                           @Value("${app.push.apns.key-id:}") String keyId,
                           @Value("${app.push.apns.team-id:}") String teamId,
                           @Value("${app.push.apns.bundle-id:kr.moondeuk.app}") String bundleId,
                           @Value("${app.push.apns.sandbox:false}") boolean sandbox) {
        this.configured = !keyP8.isBlank() && !keyId.isBlank() && !teamId.isBlank();
        this.jwtSigner = configured ? new ApnsJwtSigner(keyP8, keyId, teamId) : null;
        this.topic = bundleId;
        this.host = sandbox ? "https://api.sandbox.push.apple.com" : "https://api.push.apple.com";
    }

    @Override
    public boolean supports(PushTokenKind kind) {
        return kind == PushTokenKind.APNS_ALERT;
    }

    @Override
    public boolean ready() {
        return configured;
    }

    static Map<String, Object> payload(ReminderMessage message) {
        Map<String, Object> payload = new java.util.HashMap<>(message.extras());
        payload.put("aps", Map.of(
                "alert", Map.of("title", message.title(), "body", message.body()),
                "sound", "default"));
        payload.put("type", message.deeplinkType());
        return payload;
    }

    @Override
    public boolean send(PushToken token, ReminderMessage message) {
        try {
            String payload = objectMapper.writeValueAsString(payload(message));
            HttpRequest request = HttpRequest.newBuilder(URI.create(host + "/3/device/" + token.token()))
                    .header("authorization", "bearer " + jwtSigner.currentJwt())
                    .header("apns-topic", topic)
                    .header("apns-push-type", "alert")
                    .header("apns-priority", "10")
                    .POST(HttpRequest.BodyPublishers.ofString(payload))
                    .build();
            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() == 200) {
                return true;
            }
            if (response.statusCode() == 410 || response.body().contains("BadDeviceToken")) {
                return false;
            }
            throw new IllegalStateException(
                    "APNs alert 발송 실패: status=" + response.statusCode() + " body=" + response.body());
        } catch (java.io.IOException | InterruptedException e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            throw new IllegalStateException("APNs 요청 실패", e);
        }
    }
}
