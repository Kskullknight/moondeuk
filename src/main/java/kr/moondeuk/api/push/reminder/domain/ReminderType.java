package kr.moondeuk.api.push.reminder.domain;

/**
 * 리마인더 종류 (DEV-592) — kind 는 발송 이력 키, deeplinkType 은 클라 라우팅 키
 * (reminder_create=소스 선택, reminder_review=오늘의 복습).
 * 복습 이탈 일차는 설정(app.push.reminder.lapsed-days)에서 오므로 enum 이 아니라 동적 생성이다.
 */
public record ReminderType(String kind, String deeplinkType) {

    public static final String SIGNUP_KIND = "SIGNUP_NO_QUIZ";

    public static ReminderType signupNoQuiz() {
        return new ReminderType(SIGNUP_KIND, "reminder_create");
    }

    public static ReminderType reviewLapsed(int daysAgo) {
        return new ReminderType("REVIEW_LAPSED_" + daysAgo + "D", "reminder_review");
    }
}
