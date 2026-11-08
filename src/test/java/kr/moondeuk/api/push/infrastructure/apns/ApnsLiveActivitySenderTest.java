package kr.moondeuk.api.push.infrastructure.apns;

import kr.moondeuk.api.push.application.PushSendResult;
import kr.moondeuk.api.push.domain.PushPlatform;
import kr.moondeuk.api.push.domain.PushToken;
import kr.moondeuk.api.push.domain.PushTokenKind;
import kr.moondeuk.api.review.reviewcard.repository.TodayReviewReader;
import kr.moondeuk.api.review.reviewcard.repository.TodayReviewRow;
import org.junit.jupiter.api.Test;

import java.net.http.HttpResponse;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ApnsLiveActivitySenderTest {

    static final PushToken TOKEN = new PushToken("tok", "m1", PushPlatform.IOS, PushTokenKind.LA_START);
    static final TodayReviewRow CARD = new TodayReviewRow("q1", "질문", "답", Instant.EPOCH, null, null, false);

    final List<String> posted = new ArrayList<>();

    ApnsLiveActivitySender sender(List<TodayReviewRow> due, int status, String body) {
        TodayReviewReader reader = mock(TodayReviewReader.class);
        when(reader.findDueBefore(org.mockito.ArgumentMatchers.eq("m1"), org.mockito.ArgumentMatchers.any()))
                .thenReturn(due);
        return new ApnsLiveActivitySender(reader, (deviceToken, payload) -> {
            posted.add(deviceToken);
            return response(status, body);
        });
    }

    @SuppressWarnings("unchecked")
    static HttpResponse<String> response(int status, String body) {
        HttpResponse<String> response = mock(HttpResponse.class);
        when(response.statusCode()).thenReturn(status);
        when(response.body()).thenReturn(body);
        return response;
    }

    @Test
    void 기존_ApnsLiveActivitySender는_LA_RESTART를_지원하지_않는다() {
        assertThat(sender(List.of(), 200, "").supports(PushTokenKind.LA_RESTART)).isFalse();
    }

    @Test
    void due가_없으면_SKIPPED를_반환하고_HTTP를_호출하지_않는다() {
        assertThat(sender(List.of(), 200, "").send(TOKEN)).isEqualTo(PushSendResult.SKIPPED);
        assertThat(posted).isEmpty();
    }

    @Test
    void APNs_200이면_SENT를_반환한다() {
        assertThat(sender(List.of(CARD), 200, "").send(TOKEN)).isEqualTo(PushSendResult.SENT);
        assertThat(posted).containsExactly("tok");
    }

    @Test
    void APNs_410이면_INVALID_TOKEN을_반환한다() {
        assertThat(sender(List.of(CARD), 410, "").send(TOKEN)).isEqualTo(PushSendResult.INVALID_TOKEN);
    }

    @Test
    void BadDeviceToken이면_INVALID_TOKEN을_반환한다() {
        assertThat(sender(List.of(CARD), 400, "{\"reason\":\"BadDeviceToken\"}").send(TOKEN))
                .isEqualTo(PushSendResult.INVALID_TOKEN);
    }

    @Test
    void 그_외_APNs_오류는_예외를_던진다() {
        ApnsLiveActivitySender sender = sender(List.of(CARD), 500, "{\"reason\":\"InternalServerError\"}");

        assertThatThrownBy(() -> sender.send(TOKEN))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("status=500");
    }
}
