package kr.moondeuk.api.push.infrastructure.fcm;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.auth.oauth2.GoogleCredentials;
import kr.moondeuk.api.push.application.PushSender;
import kr.moondeuk.api.push.domain.PushToken;
import kr.moondeuk.api.push.domain.PushTokenKind;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.ByteArrayInputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.Map;

/**
 * FCM 데이터 메시지 발송 (DEV-528, AOS) — 알림 배너 없이 앱만 깨운다.
 * 앱이 깨어나면 스스로 큐를 동기화하므로 페이로드는 type 만 싣는다.
 * 서비스 계정(app.push.fcm.service-account-json) 미설정이면 {@link #ready()} false.
 */
@Slf4j
@Component
public class FcmDataSender implements PushSender {

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final GoogleCredentials credentials;
    private final String sendUrl;
    private final HttpClient httpClient = HttpClient.newHttpClient();

    public FcmDataSender(@Value("${app.push.fcm.service-account-json:}") String serviceAccountJson) {
        GoogleCredentials parsed = null;
        String projectId = null;
        if (!serviceAccountJson.isBlank()) {
            try {
                parsed = GoogleCredentials
                        .fromStream(new ByteArrayInputStream(serviceAccountJson.getBytes(StandardCharsets.UTF_8)))
                        .createScoped("https://www.googleapis.com/auth/firebase.messaging");
                projectId = objectMapper.readTree(serviceAccountJson).path("project_id").asText(null);
            } catch (Exception e) {
                log.error("FCM 서비스 계정 파싱 실패 — FCM 발송 비활성", e);
            }
        }
        this.credentials = parsed;
        this.sendUrl = projectId == null ? null
                : "https://fcm.googleapis.com/v1/projects/" + projectId + "/messages:send";
    }

    @Override
    public boolean supports(PushTokenKind kind) {
        return kind == PushTokenKind.FCM;
    }

    @Override
    public boolean ready() {
        return credentials != null && sendUrl != null;
    }

    @Override
    public boolean send(PushToken token) {
        try {
            credentials.refreshIfExpired();
            String body = objectMapper.writeValueAsString(Map.of("message", Map.of(
                    "token", token.token(),
                    "android", Map.of("priority", "HIGH"),
                    "data", Map.of("type", "review_due")
            )));
            HttpRequest request = HttpRequest.newBuilder(URI.create(sendUrl))
                    .header("Authorization", "Bearer " + credentials.getAccessToken().getTokenValue())
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body))
                    .build();
            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() == 200) {
                return true;
            }
            // UNREGISTERED(404)·INVALID_ARGUMENT 의 잘못된 토큰 = 무효 토큰 — 정리 대상
            if (response.statusCode() == 404 || response.body().contains("UNREGISTERED")) {
                return false;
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
