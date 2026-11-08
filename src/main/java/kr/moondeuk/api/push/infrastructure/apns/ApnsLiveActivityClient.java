package kr.moondeuk.api.push.infrastructure.apns;

import com.fasterxml.jackson.databind.ObjectMapper;
import kr.moondeuk.api.push.application.PushSendResult;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;

/** APNs liveactivity 푸시 전송과 응답 판정. 페이로드는 호출자가 정한다. */
@Component
public class ApnsLiveActivityClient {

    /** APNs HTTP 호출 경계 — 응답 판정을 네트워크 없이 검증할 수 있게 분리한다. */
    @FunctionalInterface
    public interface Transport {
        HttpResponse<String> post(String deviceToken, String payload) throws IOException, InterruptedException;
    }

    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(5);
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(10);

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final Transport transport;
    private final boolean configured;

    @Autowired
    public ApnsLiveActivityClient(@Value("${app.push.apns.key:}") String keyP8,
                                  @Value("${app.push.apns.key-id:}") String keyId,
                                  @Value("${app.push.apns.team-id:}") String teamId,
                                  @Value("${app.push.apns.bundle-id:kr.moondeuk.app}") String bundleId,
                                  @Value("${app.push.apns.sandbox:false}") boolean sandbox) {
        this.configured = !keyP8.isBlank() && !keyId.isBlank() && !teamId.isBlank();
        ApnsJwtSigner jwtSigner = configured ? new ApnsJwtSigner(keyP8, keyId, teamId) : null;
        // push-to-start 토픽은 <bundle>.push-type.liveactivity 고정 (Apple 규격)
        String topic = bundleId + ".push-type.liveactivity";
        String host = sandbox ? "https://api.sandbox.push.apple.com" : "https://api.push.apple.com";
        HttpClient httpClient = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_2)
                .connectTimeout(CONNECT_TIMEOUT)
                .build();
        this.transport = (deviceToken, payload) -> httpClient.send(
                buildRequest(host, deviceToken, topic, jwtSigner.currentJwt(), payload),
                HttpResponse.BodyHandlers.ofString());
    }

    // 스케줄 스레드가 하나라 APNs 가 멈추면 다른 @Scheduled 까지 멈춘다 — 타임아웃은 필수다.
    static HttpRequest buildRequest(String host, String deviceToken, String topic, String jwt, String payload) {
        return HttpRequest.newBuilder(URI.create(host + "/3/device/" + deviceToken))
                .timeout(REQUEST_TIMEOUT)
                .header("authorization", "bearer " + jwt)
                .header("apns-topic", topic)
                .header("apns-push-type", "liveactivity")
                .header("apns-priority", "10")
                .POST(HttpRequest.BodyPublishers.ofString(payload))
                .build();
    }

    public ApnsLiveActivityClient(Transport transport) {
        this.transport = transport;
        this.configured = true;
    }

    public boolean ready() {
        return configured;
    }

    public PushSendResult send(String deviceToken, Map<String, Object> payload) {
        try {
            HttpResponse<String> response = transport.post(deviceToken, objectMapper.writeValueAsString(payload));
            if (response.statusCode() == 200) {
                return PushSendResult.SENT;
            }
            // 410 Gone·400 BadDeviceToken = 무효 토큰 — 정리 대상
            if (response.statusCode() == 410 || response.body().contains("BadDeviceToken")) {
                return PushSendResult.INVALID_TOKEN;
            }
            throw new IllegalStateException(
                    "APNs 발송 실패: status=" + response.statusCode() + " body=" + response.body());
        } catch (IOException | InterruptedException e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            throw new IllegalStateException("APNs 요청 실패", e);
        }
    }
}
