package kr.moondeuk.api.push.infrastructure.apns;

import kr.moondeuk.api.push.reminder.domain.ReminderMessage;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

// DEV-632: 리포트 딥링크 필드(extras)는 aps 밖 최상위 커스텀 키로 싣는다 — 클라가 type 과 같은 위치에서 읽는다.
class ApnsAlertSenderPayloadTest {

    @Test
    void APNs_alert_페이로드에_extras가_최상위_커스텀_키로_들어간다() {
        ReminderMessage message = new ReminderMessage("제목", "본문", "report_ready",
                Map.of("folderId", "f1", "reportId", "r1"));

        Map<String, Object> payload = ApnsAlertSender.payload(message);

        assertThat(payload)
                .containsEntry("type", "report_ready")
                .containsEntry("folderId", "f1")
                .containsEntry("reportId", "r1")
                .containsKey("aps");
    }

    @Test
    void extras가_없는_기존_리마인더_페이로드는_aps와_type만_있다() {
        ReminderMessage message = new ReminderMessage("제목", "본문", "reminder_review");

        Map<String, Object> payload = ApnsAlertSender.payload(message);

        assertThat(payload).containsOnlyKeys("aps", "type");
    }
}
