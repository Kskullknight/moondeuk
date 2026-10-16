package kr.moondeuk.api.support;

import kr.moondeuk.api.push.domain.PushToken;
import kr.moondeuk.api.push.domain.PushTokenKind;
import kr.moondeuk.api.push.reminder.application.ReminderSender;
import kr.moondeuk.api.push.reminder.domain.ReminderMessage;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * 브로드캐스트 푸시(DEV-619) 통합 테스트용 발송 기록기.
 *
 * <p>운영 ReminderSender 구현(FCM·APNS)은 테스트 컨텍스트에서 키 미설정으로 ready=false라
 * 실발송 경로를 검증할 수 없다 — 이 빈이 ready=true로 발송을 받아 기록한다.
 * {@link ApiTestConfig}에 등록되며, 테스트는 {@code @BeforeEach}에서 {@link #reset()}을 호출할 것.
 *
 * <p>주의: 기존 ReminderScheduler(21:00 KST cron)도 이 센더를 보고 ready 판정이 참이 되므로
 * 테스트 프로퍼티에서 {@code app.push.reminder.cron=-}로 스케줄을 꺼 둔다.
 */
public class RecordingReminderSender implements ReminderSender {

    public record Sent(PushToken token, ReminderMessage message) {
    }

    private final List<Sent> sent = new CopyOnWriteArrayList<>();
    private volatile String failForMemberId;

    @Override
    public boolean supports(PushTokenKind kind) {
        return kind == PushTokenKind.FCM || kind == PushTokenKind.APNS_ALERT;
    }

    @Override
    public boolean ready() {
        return true;
    }

    @Override
    public boolean send(PushToken token, ReminderMessage message) {
        if (token.memberId().equals(failForMemberId)) {
            throw new IllegalStateException("테스트 주입 발송 실패: " + token.memberId());
        }
        sent.add(new Sent(token, message));
        return true;
    }

    // --- 테스트 조작·관찰 ---

    public void reset() {
        sent.clear();
        failForMemberId = null;
    }

    /** 해당 회원에게 발송 시도 시 예외를 던진다. null이면 해제. */
    public void failFor(String memberId) {
        this.failForMemberId = memberId;
    }

    public long totalSends() {
        return sent.size();
    }

    public long sendCountTo(String memberId) {
        return sent.stream().filter(s -> s.token().memberId().equals(memberId)).count();
    }

    public ReminderMessage lastMessageTo(String memberId) {
        return sent.stream()
                .filter(s -> s.token().memberId().equals(memberId))
                .reduce((first, second) -> second)
                .map(Sent::message)
                .orElseThrow(() -> new AssertionError("발송 기록 없음: " + memberId));
    }
}
