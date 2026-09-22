package kr.moondeuk.api.push.infrastructure.apns;

import com.fasterxml.jackson.databind.ObjectMapper;
import kr.moondeuk.api.push.application.PushSender;
import kr.moondeuk.api.push.domain.PushToken;
import kr.moondeuk.api.push.domain.PushTokenKind;
import kr.moondeuk.api.review.reviewcard.repository.TodayReviewReader;
import kr.moondeuk.api.review.reviewcard.repository.TodayReviewRow;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Instant;
import java.util.List;

/**
 * APNs push-to-start Live Activity 발송 (DEV-528, iOS 17.2+).
 *
 * 잠금화면 위젯을 서버가 직접 시작한다 — 페이로드에 attributes/content-state(첫 due 카드)를
 * 통째로 싣는다. FCM 중계는 이 푸시 타입을 지원하지 않아 APNs 직통이다.
 * 키(app.push.apns.key) 미설정이면 {@link #ready()} false — dev 환경에서 조용히 빠진다.
 */
@Slf4j
@Component
public class ApnsLiveActivitySender implements PushSender {

    private final TodayReviewReader todayReviewReader;
    private final ApnsJwtSigner jwtSigner;
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final HttpClient httpClient = HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_2)
            .build();

    private final String topic;
    private final String host;
    private final boolean configured;

    public ApnsLiveActivitySender(TodayReviewReader todayReviewReader,
                                  @Value("${app.push.apns.key:}") String keyP8,
                                  @Value("${app.push.apns.key-id:}") String keyId,
                                  @Value("${app.push.apns.team-id:}") String teamId,
                                  @Value("${app.push.apns.bundle-id:kr.moondeuk.app}") String bundleId,
                                  @Value("${app.push.apns.sandbox:false}") boolean sandbox) {
        this.todayReviewReader = todayReviewReader;
        this.configured = !keyP8.isBlank() && !keyId.isBlank() && !teamId.isBlank();
        this.jwtSigner = configured ? new ApnsJwtSigner(keyP8, keyId, teamId) : null;
        // push-to-start 토픽은 <bundle>.push-type.liveactivity 고정 (Apple 규격)
        this.topic = bundleId + ".push-type.liveactivity";
        this.host = sandbox ? "https://api.sandbox.push.apple.com" : "https://api.push.apple.com";
    }

    @Override
    public boolean supports(PushTokenKind kind) {
        return kind == PushTokenKind.LA_START;
    }

    @Override
    public boolean ready() {
        return configured;
    }

    @Override
    public boolean send(PushToken token) {
        List<TodayReviewRow> due = todayReviewReader.findDueBefore(token.memberId(), Instant.now());
        if (due.isEmpty()) {
            return true; // 발사기 재검증과 이 조회 사이에 채점됨 — 정상, 토큰 유지
        }
        try {
            String payload = objectMapper.writeValueAsString(
                    ApnsLiveActivityPayload.startPayload(due.getFirst(), due.size()));
            HttpRequest request = HttpRequest.newBuilder(URI.create(host + "/3/device/" + token.token()))
                    .header("authorization", "bearer " + jwtSigner.currentJwt())
                    .header("apns-topic", topic)
                    .header("apns-push-type", "liveactivity")
                    .header("apns-priority", "10")
                    .POST(HttpRequest.BodyPublishers.ofString(payload))
                    .build();
            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() == 200) {
                return true;
            }
            // 410 Gone·400 BadDeviceToken = 무효 토큰 — 정리 대상
            if (response.statusCode() == 410 || response.body().contains("BadDeviceToken")) {
                return false;
            }
            throw new IllegalStateException(
                    "APNs 발송 실패: status=" + response.statusCode() + " body=" + response.body());
        } catch (java.io.IOException | InterruptedException e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            throw new IllegalStateException("APNs 요청 실패", e);
        }
    }
}
