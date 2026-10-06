package kr.moondeuk.api.push.reminder.application;

import kr.moondeuk.api.push.reminder.domain.ReminderMessage;
import kr.moondeuk.api.push.reminder.domain.ReminderType;

/** 리마인더 문구 (DEV-592, 2026-10-06 확정) — 한 곳에서만 수정한다. */
final class ReminderCopy {

    private ReminderCopy() {
    }

    static ReminderMessage signupNoQuiz(ReminderType type) {
        return new ReminderMessage(
                "문득",
                "1분만에 퀴즈 만들고 자동 복습 시작해요! ✏️",
                type.deeplinkType());
    }

    static ReminderMessage reviewLapsed(ReminderType type, long dueCount) {
        return new ReminderMessage(
                "문득",
                "다 까먹기 전에 밀린 복습 " + dueCount + "개 다시 시작해요. 📚",
                type.deeplinkType());
    }
}
