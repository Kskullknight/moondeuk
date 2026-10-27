package kr.moondeuk.api.push.generation.application;

import kr.moondeuk.api.push.domain.PushPlatform;
import kr.moondeuk.api.push.domain.PushToken;
import kr.moondeuk.api.push.domain.PushTokenKind;
import kr.moondeuk.api.push.reminder.application.ReminderSender;
import kr.moondeuk.api.push.reminder.domain.ReminderMessage;
import kr.moondeuk.api.push.reminder.repository.ReminderStore;
import kr.moondeuk.api.push.repository.PushTokenStore;
import kr.moondeuk.api.review.generation.domain.QuizGenerationMode;
import kr.moondeuk.api.review.generation.domain.QuizGenerationSucceededEvent;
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

/**
 * DEV-634 §E·§F-9: 생성 완료 푸시 — 잡 SUCCEEDED 사건을 받아 폴더 주인에게 {@code folder} 딥링크 알림을 보낸다.
 * ReportReadyNotifier 와 같은 패턴(리마인더 센더 재사용, 수신거부 토글, 토큰별 실패 격리, 무효 토큰 정리).
 *
 * <p>구현 클래스·사건은 아직 없다. 테스트가 계약을 먼저 고정하며 구현은 아래 시그니처를 따른다.
 * <pre>
 * package kr.moondeuk.api.review.generation.domain;
 * public enum QuizGenerationMode { GENERATE, REGENERATE }          // quiz_generation_job.mode(V23)
 * // 잡이 SUCCEEDED 로 저장된 뒤 한 번 발행 — memberId·folderName 은 잡의 값(폴더 주인·확정 폴더명)
 * public record QuizGenerationSucceededEvent(String jobId, String memberId, String folderId,
 *                                            String folderName, QuizGenerationMode mode) {}
 *
 * package kr.moondeuk.api.push.generation.application;
 * public class GenerationReadyNotifier {
 *     public GenerationReadyNotifier(ReminderStore reminderStore, PushTokenStore tokenStore,
 *                                    List&lt;ReminderSender&gt; senders, PostHogAnalytics analytics);
 *     &#64;Async("virtualTaskExecutor") &#64;EventListener
 *     public void onGenerationSucceeded(QuizGenerationSucceededEvent event);
 * }
 *
 * // PostHogAnalytics 에 추가 — reportReadySent 와 같은 방식(reminder_sent, type=folder)
 * public void generationReadySent(String memberId, String folderId, String jobId, String mode);
 * </pre>
 */
class GenerationReadyNotifierTest {

    static final QuizGenerationSucceededEvent GENERATE =
            new QuizGenerationSucceededEvent("job-1", "m1", "f1", "생물학 1단원", QuizGenerationMode.GENERATE);
    static final QuizGenerationSucceededEvent REGENERATE =
            new QuizGenerationSucceededEvent("job-2", "m1", "f1", "생물학 1단원", QuizGenerationMode.REGENERATE);

    FakeReminderStore reminderStore;
    FakeTokenStore tokenStore;
    RecordingSender sender;
    RecordingPostHogAnalytics analytics;

    @BeforeEach
    void setUp() {
        reminderStore = new FakeReminderStore();
        tokenStore = new FakeTokenStore();
        sender = new RecordingSender();
        analytics = new RecordingPostHogAnalytics();
    }

    GenerationReadyNotifier notifier() {
        return new GenerationReadyNotifier(reminderStore, tokenStore, List.of(sender), analytics);
    }

    @Test
    void 성공한_잡의_폴더_주인_토큰마다_folder_알림을_보낸다() {
        tokenStore.tokens.put("m1", List.of(fcmToken("m1", "a"), apnsToken("m1", "b")));

        notifier().onGenerationSucceeded(GENERATE);

        assertThat(sender.sent).extracting(s -> s.token().token()).containsExactly("a", "b");
        assertThat(sender.sent).allSatisfy(s -> assertThat(s.message().deeplinkType()).isEqualTo("folder"));
    }

    @Test
    void 알림에_folderId와_jobId를_딥링크_필드로_싣는다() {
        tokenStore.tokens.put("m1", List.of(fcmToken("m1", "a")));

        notifier().onGenerationSucceeded(REGENERATE);

        assertThat(sender.sent.get(0).message().extras())
                .containsEntry("folderId", "f1")
                .containsEntry("jobId", "job-2")
                .doesNotContainKey("reportId");
    }

    @Test
    void GENERATE_문구는_퀴즈_준비_완료다() {
        tokenStore.tokens.put("m1", List.of(fcmToken("m1", "a")));

        notifier().onGenerationSucceeded(GENERATE);

        ReminderMessage message = sender.sent.get(0).message();
        assertThat(message.title()).isEqualTo("📝 생물학 1단원 퀴즈 준비 완료!");
        assertThat(message.body()).isEqualTo("지금 바로 첫 문제를 풀어보세요");
    }

    @Test
    void REGENERATE_문구는_약점_맞춤_퀴즈_도착이다() {
        tokenStore.tokens.put("m1", List.of(fcmToken("m1", "a")));

        notifier().onGenerationSucceeded(REGENERATE);

        ReminderMessage message = sender.sent.get(0).message();
        assertThat(message.title()).isEqualTo("🎯 생물학 1단원 약점 맞춤 퀴즈 도착!");
        assertThat(message.body()).isEqualTo("틀렸던 개념 위주로 새로 만들었어요. 한 바퀴 더 돌아볼까요?");
    }

    @Test
    void 폴더명이_길면_제목에서_잘라_쓴다() {
        String longName = "가".repeat(60);
        tokenStore.tokens.put("m1", List.of(fcmToken("m1", "a")));

        notifier().onGenerationSucceeded(
                new QuizGenerationSucceededEvent("job-3", "m1", "f1", longName, QuizGenerationMode.GENERATE));

        String title = sender.sent.get(0).message().title();
        assertThat(title).doesNotContain(longName).contains("가".repeat(20) + "…");
    }

    @Test
    void 수신거부한_회원에게는_보내지_않는다() {
        tokenStore.tokens.put("m1", List.of(fcmToken("m1", "a")));
        reminderStore.disabled.add("m1");

        notifier().onGenerationSucceeded(GENERATE);

        assertThat(sender.sent).isEmpty();
        assertThat(analytics.generationReadySentCount("m1")).isZero();
    }

    @Test
    void 토큰이_없으면_아무것도_보내지_않고_예외도_없다() {
        assertThatCode(() -> notifier().onGenerationSucceeded(GENERATE)).doesNotThrowAnyException();

        assertThat(sender.sent).isEmpty();
        assertThat(analytics.generationReadySentCount("m1")).isZero();
    }

    @Test
    void 무효_토큰_응답이면_토큰을_정리한다() {
        tokenStore.tokens.put("m1", List.of(fcmToken("m1", "a")));
        sender.valid = false;

        notifier().onGenerationSucceeded(GENERATE);

        assertThat(tokenStore.deleted).containsExactly("m1:a");
    }

    @Test
    void 준비된_센더가_없으면_발송도_계측도_하지_않는다() {
        tokenStore.tokens.put("m1", List.of(fcmToken("m1", "a")));
        sender.ready = false;

        notifier().onGenerationSucceeded(GENERATE);

        assertThat(sender.sent).isEmpty();
        assertThat(analytics.generationReadySentCount("m1")).isZero();
    }

    @Test
    void 센더_예외는_삼키고_다른_토큰_발송은_계속한다() {
        tokenStore.tokens.put("m1", List.of(fcmToken("m1", "boom"), fcmToken("m1", "ok")));
        sender.failForToken = "boom";

        assertThatCode(() -> notifier().onGenerationSucceeded(GENERATE)).doesNotThrowAnyException();

        assertThat(sender.sent).extracting(s -> s.token().token()).containsExactly("ok");
    }

    @Test
    void 발송하면_generationReadySent를_mode와_함께_한_번_기록한다() {
        tokenStore.tokens.put("m1", List.of(fcmToken("m1", "a"), fcmToken("m1", "b")));

        notifier().onGenerationSucceeded(REGENERATE);

        assertThat(analytics.generationReadySentCount("m1")).isEqualTo(1);
        RecordingPostHogAnalytics.GenerationReadySentEvent event = analytics.lastGenerationReadySent("m1");
        assertThat(event.folderId()).isEqualTo("f1");
        assertThat(event.jobId()).isEqualTo("job-2");
        assertThat(event.mode()).isEqualTo("REGENERATE");
    }

    @Test
    void GENERATE_사건의_계측_mode는_GENERATE다() {
        tokenStore.tokens.put("m1", List.of(fcmToken("m1", "a")));

        notifier().onGenerationSucceeded(GENERATE);

        assertThat(analytics.lastGenerationReadySent("m1").mode()).isEqualTo("GENERATE");
    }

    static PushToken fcmToken(String memberId, String token) {
        return new PushToken(token, memberId, PushPlatform.ANDROID, PushTokenKind.FCM);
    }

    static PushToken apnsToken(String memberId, String token) {
        return new PushToken(token, memberId, PushPlatform.IOS, PushTokenKind.APNS_ALERT);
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
