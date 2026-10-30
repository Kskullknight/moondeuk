package kr.moondeuk.api.push.reminder.application;

import kr.moondeuk.api.push.reminder.domain.ReminderMessage;
import kr.moondeuk.api.push.reminder.domain.ReminderType;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class ReminderCopyTest {

    // 2.0 은 회독 풀이(attempt)만 해 FSRS due 가 넘어가지 않는다 — due 개수는 사실상 전체 퀴즈 수로 부풀려진다.
    // 서버는 앱 버전을 모르므로 1.5.0·2.0 공통으로 개수를 말하지 않는다(사용자 확정 2026-10-30).
    @Test
    void 복습_리마인더_문구는_밀린_개수를_말하지_않는다() {
        ReminderMessage message = ReminderCopy.reviewLapsed(ReminderType.reviewLapsed(3));

        assertThat(message.body()).isEqualTo("다 까먹기 전에 밀린 복습 다시 시작해요. 📚");
        assertThat(message.body()).doesNotContainPattern("\\d");
    }
}
