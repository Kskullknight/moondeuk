package kr.moondeuk.api.push.reminder.application;

import kr.moondeuk.api.push.reminder.domain.ReminderMessage;
import kr.moondeuk.api.push.reminder.domain.ReminderType;

/** 리마인더 문구 (DEV-592) — PM 확정 전 임시 카피, 한 곳에서만 수정한다. */
final class ReminderCopy {

    private ReminderCopy() {
    }

    static ReminderMessage signupNoQuiz(ReminderType type) {
        return new ReminderMessage(
                "문득",
                "첫 퀴즈, 1분이면 만들 수 있어요 ✏️",
                type.deeplinkType());
    }

    static ReminderMessage reviewLapsed(ReminderType type, long dueCount) {
        return new ReminderMessage(
                "문득",
                "밀린 복습 " + dueCount + "개가 기다리고 있어요 📚",
                type.deeplinkType());
    }
}
