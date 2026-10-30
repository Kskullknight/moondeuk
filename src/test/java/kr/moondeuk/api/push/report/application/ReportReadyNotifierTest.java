package kr.moondeuk.api.push.report.application;

import kr.moondeuk.api.push.domain.PushPlatform;
import kr.moondeuk.api.push.domain.PushToken;
import kr.moondeuk.api.push.domain.PushTokenKind;
import kr.moondeuk.api.push.reminder.application.ReminderSender;
import kr.moondeuk.api.push.reminder.domain.ReminderMessage;
import kr.moondeuk.api.push.reminder.repository.ReminderStore;
import kr.moondeuk.api.push.report.repository.ReportPushTargetReader;
import kr.moondeuk.api.push.report.repository.ReportPushTargetReader.ReportPushTarget;
import kr.moondeuk.api.push.repository.PushTokenStore;
import kr.moondeuk.api.review.report.domain.FolderReportCompletedEvent;
import kr.moondeuk.api.support.RecordingPostHogAnalytics;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

// DEV-632: 회독 완료(folder_report 완료) 푸시 — 리마인더 센더 재사용, 수신거부 존중, 딥링크는 리포트 화면.
class ReportReadyNotifierTest {

    static final FolderReportCompletedEvent EVENT = new FolderReportCompletedEvent("r1", "f1", 2);

    FakeTargetReader targetReader;
    FakeReminderStore reminderStore;
    FakeTokenStore tokenStore;
    RecordingSender sender;
    RecordingPostHogAnalytics analytics;

    @BeforeEach
    void setUp() {
        targetReader = new FakeTargetReader();
        reminderStore = new FakeReminderStore();
        tokenStore = new FakeTokenStore();
        sender = new RecordingSender();
        analytics = new RecordingPostHogAnalytics();
        targetReader.targets.put("f1", new ReportPushTarget("m1", "생물학 1단원"));
    }

    ReportReadyNotifier notifier() {
        return new ReportReadyNotifier(targetReader, reminderStore, tokenStore, List.of(sender), analytics);
    }

    @Test
    void 완료된_리포트의_폴더_주인_토큰마다_report_알림을_보낸다() {
        tokenStore.tokens.put("m1", List.of(fcmToken("m1", "a"), apnsToken("m1", "b")));

        notifier().onReportCompleted(EVENT);

        assertThat(sender.sent).extracting(s -> s.token().token()).containsExactly("a", "b");
        assertThat(sender.sent).allSatisfy(s -> assertThat(s.message().deeplinkType()).isEqualTo("report"));
    }

    @Test
    void 알림에_folderId와_reportId를_딥링크_필드로_싣는다() {
        tokenStore.tokens.put("m1", List.of(fcmToken("m1", "a")));

        notifier().onReportCompleted(EVENT);

        assertThat(sender.sent.get(0).message().extras())
                .containsEntry("folderId", "f1")
                .containsEntry("reportId", "r1");
    }

    @Test
    void 수신거부한_회원에게는_보내지_않는다() {
        tokenStore.tokens.put("m1", List.of(fcmToken("m1", "a")));
        reminderStore.disabled.add("m1");

        notifier().onReportCompleted(EVENT);

        assertThat(sender.sent).isEmpty();
        assertThat(analytics.reportReadySentCount("m1")).isZero();
    }

    @Test
    void 토큰이_없으면_아무것도_보내지_않고_예외도_없다() {
        assertThatCode(() -> notifier().onReportCompleted(EVENT)).doesNotThrowAnyException();

        assertThat(sender.sent).isEmpty();
    }

    @Test
    void 폴더가_없으면_아무것도_보내지_않고_예외도_없다() {
        targetReader.targets.clear();

        assertThatCode(() -> notifier().onReportCompleted(EVENT)).doesNotThrowAnyException();

        assertThat(sender.sent).isEmpty();
    }

    @Test
    void 무효_토큰_응답이면_토큰을_정리한다() {
        tokenStore.tokens.put("m1", List.of(fcmToken("m1", "a")));
        sender.valid = false;

        notifier().onReportCompleted(EVENT);

        assertThat(tokenStore.deleted).containsExactly("m1:a");
    }

    @Test
    void 준비된_센더가_없으면_발송도_계측도_하지_않는다() {
        tokenStore.tokens.put("m1", List.of(fcmToken("m1", "a")));
        sender.ready = false;

        notifier().onReportCompleted(EVENT);

        assertThat(sender.sent).isEmpty();
        assertThat(analytics.reportReadySentCount("m1")).isZero();
    }

    @Test
    void 발송하면_reminder_sent를_report_타입으로_기록한다() {
        tokenStore.tokens.put("m1", List.of(fcmToken("m1", "a")));

        notifier().onReportCompleted(EVENT);

        RecordingPostHogAnalytics.ReportReadySentEvent event = analytics.lastReportReadySent("m1");
        assertThat(event.folderId()).isEqualTo("f1");
        assertThat(event.reportId()).isEqualTo("r1");
        assertThat(event.cycleNo()).isEqualTo(2);
    }

    @Test
    void 센더_예외는_삼키고_다른_토큰_발송은_계속한다() {
        tokenStore.tokens.put("m1", List.of(fcmToken("m1", "boom"), fcmToken("m1", "ok")));
        sender.failForToken = "boom";

        assertThatCode(() -> notifier().onReportCompleted(EVENT)).doesNotThrowAnyException();

        assertThat(sender.sent).extracting(s -> s.token().token()).containsExactly("ok");
    }

    @Test
    void 제목에_폴더명을_싣는다() {
        tokenStore.tokens.put("m1", List.of(fcmToken("m1", "a")));

        notifier().onReportCompleted(new FolderReportCompletedEvent("r1", "f1", 1));

        assertThat(sender.sent.get(0).message().title()).isEqualTo("📬 생물학 1단원 1회독 완주!");
    }

    @Test
    void 제목에_회독_차수를_싣는다() {
        tokenStore.tokens.put("m1", List.of(fcmToken("m1", "a")));

        notifier().onReportCompleted(new FolderReportCompletedEvent("r1", "f1", 3));

        assertThat(sender.sent.get(0).message().title()).isEqualTo("📬 생물학 1단원 3회독 완주!");
    }

    @Test
    void 본문은_회독_리포트_도착_문구다() {
        tokenStore.tokens.put("m1", List.of(fcmToken("m1", "a")));

        notifier().onReportCompleted(EVENT);

        assertThat(sender.sent.get(0).message().body()).isEqualTo("이번 회독 리포트가 도착했어요. 지금 열어보세요");
    }

    @Test
    void 폴더명이_길면_제목에서_잘라_쓴다() {
        String longName = "가".repeat(60);
        targetReader.targets.put("f1", new ReportPushTarget("m1", longName));
        tokenStore.tokens.put("m1", List.of(fcmToken("m1", "a")));

        notifier().onReportCompleted(EVENT);

        String title = sender.sent.get(0).message().title();
        assertThat(title).doesNotContain(longName).contains("가".repeat(20) + "…");
    }

    static PushToken fcmToken(String memberId, String token) {
        return new PushToken(token, memberId, PushPlatform.ANDROID, PushTokenKind.FCM);
    }

    static PushToken apnsToken(String memberId, String token) {
        return new PushToken(token, memberId, PushPlatform.IOS, PushTokenKind.APNS_ALERT);
    }

    static class FakeTargetReader implements ReportPushTargetReader {
        Map<String, ReportPushTarget> targets = new HashMap<>();

        @Override
        public Optional<ReportPushTarget> findByFolderId(String folderId) {
            return Optional.ofNullable(targets.get(folderId));
        }
    }

    static class FakeReminderStore implements ReminderStore {
        Set<String> disabled = new HashSet<>();

        @Override
        public Optional<Instant> lastSentAt(String memberId, String kind) {
            return Optional.empty();
        }

        @Override
        public void markSent(String memberId, String kind, Instant sentAt) {
        }

        @Override
        public boolean reminderEnabled(String memberId) {
            return !disabled.contains(memberId);
        }

        @Override
        public void setReminderEnabled(String memberId, boolean enabled) {
        }

        @Override
        public void deleteAllByMemberId(String memberId) {
        }
    }

    static class FakeTokenStore implements PushTokenStore {
        Map<String, List<PushToken>> tokens = new HashMap<>();
        List<String> deleted = new ArrayList<>();

        @Override
        public void upsert(PushToken token) {
        }

        @Override
        public void deleteOwned(String memberId, String token) {
            deleted.add(memberId + ":" + token);
        }

        @Override
        public void deleteAllByMemberId(String memberId) {
        }

        @Override
        public List<PushToken> findAllByMemberId(String memberId) {
            return tokens.getOrDefault(memberId, List.of());
        }
    }

    record Sent(PushToken token, ReminderMessage message) {
    }

    static class RecordingSender implements ReminderSender {
        List<Sent> sent = new ArrayList<>();
        boolean ready = true;
        boolean valid = true;
        String failForToken;

        @Override
        public boolean supports(PushTokenKind kind) {
            return kind == PushTokenKind.FCM || kind == PushTokenKind.APNS_ALERT;
        }

        @Override
        public boolean ready() {
            return ready;
        }

        @Override
        public boolean send(PushToken token, ReminderMessage message) {
            if (token.token().equals(failForToken)) {
                throw new IllegalStateException("발송 실패");
            }
            sent.add(new Sent(token, message));
            return valid;
        }
    }
}
