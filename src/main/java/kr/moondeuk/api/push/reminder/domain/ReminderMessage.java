package kr.moondeuk.api.push.reminder.domain;

import java.util.Map;

/** extras 는 딥링크 부가 필드(DEV-632, 예: folderId·reportId) — 센더가 type 과 같은 층에 펼쳐 싣는다. */
public record ReminderMessage(String title, String body, String deeplinkType, Map<String, String> extras) {

    public ReminderMessage(String title, String body, String deeplinkType) {
        this(title, body, deeplinkType, Map.of());
    }
}
