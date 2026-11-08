package kr.moondeuk.api.push.restart.application;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import kr.moondeuk.api.push.application.PushSendResult;
import kr.moondeuk.api.push.domain.PushPlatform;
import kr.moondeuk.api.push.domain.PushToken;
import kr.moondeuk.api.push.domain.PushTokenKind;
import kr.moondeuk.api.push.infrastructure.apns.ApnsLiveActivityClient;
import kr.moondeuk.api.push.reminder.repository.ReminderSlotClaim;
import kr.moondeuk.api.push.repository.PushTokenStore;
import kr.moondeuk.api.push.restart.repository.LockscreenRestartTargetReader;
import kr.moondeuk.api.review.reviewcard.repository.TodayReviewReader;
import kr.moondeuk.api.review.reviewcard.repository.TodayReviewRow;
import kr.moondeuk.api.shared.analytics.PostHogAnalytics;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class LockscreenRestartSchedulerTest {

    static final Instant NOW = Instant.parse("2026-11-06T06:00:03.500Z"); // 15:00:03 KST
    static final Instant SLOT = Instant.parse("2026-11-06T06:00:00Z");
    static final String KIND = "LOCKSCREEN_RESTART";
    static final TodayReviewRow CARD = new TodayReviewRow("q1", "질문", "답", Instant.EPOCH, null, null, false,
            List.of("답", "오답"), 0);

    final LockscreenRestartTargetReader targets = mock(LockscreenRestartTargetReader.class);
    final TodayReviewReader cards = mock(TodayReviewReader.class);
    final ReminderSlotClaim claim = mock(ReminderSlotClaim.class);
    final PushTokenStore tokens = mock(PushTokenStore.class);
    final ApnsLiveActivityClient client = mock(ApnsLiveActivityClient.class);
    final PostHogAnalytics analytics = mock(PostHogAnalytics.class);
    final SimpleMeterRegistry meters = new SimpleMeterRegistry();

    LockscreenRestartScheduler scheduler(boolean enabled) {
        return new LockscreenRestartScheduler(targets, cards, new LockscreenRestartCardPicker(), claim, tokens,
                client, meters, analytics, enabled, 14, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    static PushToken token(String value, String memberId, PushTokenKind kind) {
        return new PushToken(value, memberId, PushPlatform.IOS, kind);
    }

    double count(String result) {
        return meters.counter("push.dispatch", "kind", "LA_RESTART", "result", result).count();
    }

    @BeforeEach
    void setUp() {
        when(client.ready()).thenReturn(true);
        when(client.send(anyString(), any())).thenReturn(PushSendResult.SENT);
        when(targets.findTargetMemberIds(any())).thenReturn(List.of("m1"));
        when(targets.findFolderId("q1")).thenReturn(Optional.of("f1"));
        when(cards.findActive(anyString())).thenReturn(List.of(CARD));
        when(claim.claim(anyString(), anyString(), any(), any())).thenReturn(true);
        when(tokens.findAllByMemberId("m1")).thenReturn(List.of(token("t1", "m1", PushTokenKind.LA_RESTART)));
    }

    @Test
    void 플래그가_꺼져_있으면_대상도_조회하지_않는다() {
        scheduler(false).dispatchSlot();

        verifyNoInteractions(targets);
    }

    @Test
    void APNs_키가_없으면_대상도_조회하지_않는다() {
        when(client.ready()).thenReturn(false);

        scheduler(true).dispatchSlot();

        verifyNoInteractions(targets);
    }

    @Test
    void 대상_유저에게_발송하고_sent를_센다() {
        scheduler(true).dispatchSlot();

        verify(client).send(eq("t1"), any());
        verify(analytics).lockscreenPushSent("m1", "LA_RESTART");
        assertThat(count("sent")).isEqualTo(1);
    }

    @Test
    void 선점에_실패하면_발송하지_않는다() {
        when(claim.claim(anyString(), anyString(), any(), any())).thenReturn(false);

        scheduler(true).dispatchSlot();

        verify(client, never()).send(anyString(), any());
    }

    @Test
    void 고를_카드가_없으면_선점도_발송도_하지_않는다() {
        when(cards.findActive("m1")).thenReturn(List.of());

        scheduler(true).dispatchSlot();

        verifyNoInteractions(claim);
        verify(client, never()).send(anyString(), any());
    }

    @Test
    void slotStart는_KST_정시로_자른다() {
        scheduler(true).dispatchSlot();

        verify(claim).claim("m1", KIND, SLOT, NOW);
    }

    @Test
    void activeSince는_14일_전이다() {
        scheduler(true).dispatchSlot();

        verify(targets).findTargetMemberIds(NOW.minus(14, ChronoUnit.DAYS));
    }

    @Test
    void 기기가_2대면_선점은_1번_발송은_2번이다() {
        when(tokens.findAllByMemberId("m1")).thenReturn(List.of(
                token("t1", "m1", PushTokenKind.LA_RESTART), token("t2", "m1", PushTokenKind.LA_RESTART)));

        scheduler(true).dispatchSlot();

        verify(claim, times(1)).claim(anyString(), anyString(), any(), any());
        verify(client, times(2)).send(anyString(), any());
    }

    @Test
    void LA_START_토큰에는_보내지_않는다() {
        when(tokens.findAllByMemberId("m1")).thenReturn(List.of(
                token("old", "m1", PushTokenKind.LA_START), token("t1", "m1", PushTokenKind.LA_RESTART)));

        scheduler(true).dispatchSlot();

        verify(client, never()).send(eq("old"), any());
        verify(client).send(eq("t1"), any());
    }

    @Test
    void 무효_토큰은_삭제하고_invalid_token을_센다() {
        when(client.send(eq("t1"), any())).thenReturn(PushSendResult.INVALID_TOKEN);

        scheduler(true).dispatchSlot();

        verify(tokens).deleteOwned("m1", "t1");
        assertThat(count("invalid_token")).isEqualTo(1);
    }

    @Test
    void 앞_토큰이_실패해도_같은_유저의_다음_토큰에_보낸다() {
        when(tokens.findAllByMemberId("m1")).thenReturn(List.of(
                token("t1", "m1", PushTokenKind.LA_RESTART), token("t2", "m1", PushTokenKind.LA_RESTART)));
        when(client.send(eq("t1"), any())).thenThrow(new IllegalStateException("APNs 실패"));

        scheduler(true).dispatchSlot();

        verify(client).send(eq("t2"), any());
        assertThat(count("failed")).isEqualTo(1);
        assertThat(count("sent")).isEqualTo(1);
    }

    @Test
    void 한_유저가_실패해도_다음_유저에게_보낸다() {
        when(targets.findTargetMemberIds(any())).thenReturn(List.of("m1", "m2"));
        when(tokens.findAllByMemberId("m2")).thenReturn(List.of(token("t2", "m2", PushTokenKind.LA_RESTART)));
        when(client.send(eq("t1"), any())).thenThrow(new IllegalStateException("APNs 실패"));

        scheduler(true).dispatchSlot();

        verify(client).send(eq("t2"), any());
        assertThat(count("failed")).isEqualTo(1);
        assertThat(count("sent")).isEqualTo(1);
    }
}
