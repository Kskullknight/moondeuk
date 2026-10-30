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

    // 개수는 싣지 않는다(2026-10-30) — 2.0 은 회독 풀이만 해 FSRS due 가 안 넘어가 개수가 전체 퀴즈 수로 부풀려지고,
    // 서버는 앱 버전을 몰라 1.5.0·2.0 을 가를 수 없다.
    static ReminderMessage reviewLapsed(ReminderType type) {
        return new ReminderMessage(
                "문득",
                "다 까먹기 전에 밀린 복습 다시 시작해요. 📚",
                type.deeplinkType());
    }
}
