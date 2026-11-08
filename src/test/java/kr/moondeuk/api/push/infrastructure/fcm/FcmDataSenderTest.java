package kr.moondeuk.api.push.infrastructure.fcm;

import kr.moondeuk.api.push.application.PushSendResult;
import kr.moondeuk.api.push.domain.PushPlatform;
import kr.moondeuk.api.push.domain.PushToken;
import kr.moondeuk.api.push.domain.PushTokenKind;
import org.junit.jupiter.api.Test;

import java.net.http.HttpResponse;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class FcmDataSenderTest {

    static final PushToken TOKEN = new PushToken("tok", "m1", PushPlatform.ANDROID, PushTokenKind.FCM);

    @SuppressWarnings("unchecked")
    PushSendResult send(int status, String body) throws Exception {
        FcmMessagingClient client = mock(FcmMessagingClient.class);
        HttpResponse<String> response = mock(HttpResponse.class);
        when(response.statusCode()).thenReturn(status);
        when(response.body()).thenReturn(body);
        when(client.post(any())).thenReturn(response);
        return new FcmDataSender(client).send(TOKEN);
    }

    @Test
    void FCM_정상_발송이면_SENT를_반환한다() throws Exception {
        assertThat(send(200, "{}")).isEqualTo(PushSendResult.SENT);
    }

    @Test
    void FCM_무효_토큰이면_INVALID_TOKEN을_반환한다() throws Exception {
        assertThat(send(404, "{\"error\":{\"status\":\"UNREGISTERED\"}}")).isEqualTo(PushSendResult.INVALID_TOKEN);
    }
}
