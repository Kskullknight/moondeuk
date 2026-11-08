package kr.moondeuk.api.push.infrastructure.apns;

import org.junit.jupiter.api.Test;

import java.net.http.HttpRequest;
import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

class ApnsLiveActivityClientTest {

    @Test
    void 요청에_타임아웃이_있다() {
        HttpRequest request = ApnsLiveActivityClient.buildRequest("https://apns.test", "tok", "topic", "jwt", "{}");

        assertThat(request.timeout()).contains(Duration.ofSeconds(10));
    }
}
