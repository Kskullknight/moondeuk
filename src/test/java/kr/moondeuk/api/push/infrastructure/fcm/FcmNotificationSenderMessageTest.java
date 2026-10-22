package kr.moondeuk.api.push.infrastructure.fcm;

import kr.moondeuk.api.push.domain.PushPlatform;
import kr.moondeuk.api.push.domain.PushToken;
import kr.moondeuk.api.push.domain.PushTokenKind;
import kr.moondeuk.api.push.reminder.domain.ReminderMessage;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

// DEV-632: FCM 은 data-only 메시지라 리포트 딥링크 필드(extras)도 data 에 함께 싣는다.
class FcmNotificationSenderMessageTest {

    static final PushToken TOKEN = new PushToken("tok", "m1", PushPlatform.ANDROID, PushTokenKind.FCM);

    @Test
    void FCM_data에_extras가_들어간다() {
        ReminderMessage message = new ReminderMessage("제목", "본문", "report_ready",
                Map.of("folderId", "f1", "reportId", "r1"));

        Map<String, String> data = data(FcmNotificationSender.message(TOKEN, message));

        assertThat(data)
                .containsEntry("type", "report_ready")
                .containsEntry("title", "제목")
                .containsEntry("body", "본문")
                .containsEntry("folderId", "f1")
                .containsEntry("reportId", "r1");
    }

    @Test
    void 기존_리마인더의_FCM_data는_type_title_body_그대로다() {
        ReminderMessage message = new ReminderMessage("제목", "본문", "reminder_review");

        Map<String, String> data = data(FcmNotificationSender.message(TOKEN, message));

        assertThat(data).containsOnlyKeys("type", "title", "body");
    }

    @SuppressWarnings("unchecked")
    private static Map<String, String> data(Map<String, Object> body) {
        Map<String, Object> inner = (Map<String, Object>) body.get("message");
        return (Map<String, String>) inner.get("data");
    }
}
