package kr.moondeuk.api.push.infrastructure.fcm;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.auth.oauth2.GoogleCredentials;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;

/**
 * FCM v1 발송 공통 클라이언트 (DEV-592 추출) — 서비스 계정 파싱·토큰 갱신·HTTP 전송을 모은다.
 * 미설정이면 {@link #ready()} false — 센더들이 스스로 빠진다.
 */
@Slf4j
@Component
public class FcmMessagingClient {

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final GoogleCredentials credentials;
    private final String sendUrl;
    private final HttpClient httpClient = HttpClient.newHttpClient();

    public FcmMessagingClient(@Value("${app.push.fcm.service-account-json:}") String serviceAccountJson) {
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

    public boolean ready() {
        return credentials != null && sendUrl != null;
    }

    public HttpResponse<String> post(Object message) throws IOException, InterruptedException {
        credentials.refreshIfExpired();
        String body = objectMapper.writeValueAsString(message);
        HttpRequest request = HttpRequest.newBuilder(URI.create(sendUrl))
                .header("Authorization", "Bearer " + credentials.getAccessToken().getTokenValue())
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();
        return httpClient.send(request, HttpResponse.BodyHandlers.ofString());
    }
}
