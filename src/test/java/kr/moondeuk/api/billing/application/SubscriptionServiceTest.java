package kr.moondeuk.api.billing.application;

import kr.moondeuk.api.billing.api.dto.RevenueCatWebhookRequest;
import kr.moondeuk.api.billing.domain.MemberSubscription;
import kr.moondeuk.api.billing.domain.repository.MemberSubscriptionRepository;
import kr.moondeuk.api.billing.domain.repository.RevenueCatEventRepository;
import kr.moondeuk.api.credit.application.CreditService;
import kr.moondeuk.api.credit.domain.CreditTransactionType;
import kr.moondeuk.api.member.domain.Email;
import kr.moondeuk.api.member.domain.LoginProvider;
import kr.moondeuk.api.member.domain.Member;
import kr.moondeuk.api.member.domain.repository.MemberRepository;
import kr.moondeuk.api.shared.analytics.PostHogAnalytics;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class SubscriptionServiceTest {

    private final RevenueCatEventRepository eventRepository = mock(RevenueCatEventRepository.class);
    private final MemberSubscriptionRepository subscriptionRepository = mock(MemberSubscriptionRepository.class);
    private final MemberRepository memberRepository = mock(MemberRepository.class);
    private final CreditService creditService = mock(CreditService.class);
    private final BillingProperties properties = new BillingProperties(
            new BillingProperties.RevenueCatProperties("token", null),
            new BillingProperties.CreditPackProperties("moondeuk_credit_10", 10));
    private final PostHogAnalytics analytics = mock(PostHogAnalytics.class);
    private final SubscriptionService service = new SubscriptionService(
            eventRepository, subscriptionRepository, memberRepository, creditService, properties, analytics);

    private static RevenueCatWebhookRequest.Event event(String id, String memberId, Long expirationAtMs) {
        return new RevenueCatWebhookRequest.Event(id, "INITIAL_PURCHASE", memberId,
                List.of("premium"), expirationAtMs, "moondeuk_basic:monthly", "NORMAL", "GPA.1", "PLAY_STORE", "SANDBOX", null);
    }

    private static RevenueCatWebhookRequest.Event typedEvent(String id, String type, Long expirationAtMs) {
        return new RevenueCatWebhookRequest.Event(id, type, "m1",
                List.of("premium"), expirationAtMs, "moondeuk_basic:monthly", "NORMAL", "GPA.1", "PLAY_STORE", "SANDBOX", null);
    }

    private static RevenueCatWebhookRequest.Event packEvent(String id, String memberId, String productId) {
        return new RevenueCatWebhookRequest.Event(id, "NON_RENEWING_PURCHASE", memberId,
                List.of(), null, productId, "NORMAL", "GPA.2", "PLAY_STORE", "SANDBOX", null);
    }

    private static RevenueCatWebhookRequest.Event cancellationEvent(String id, String memberId, String productId,
                                                                    String cancelReason, Long expirationAtMs) {
        return new RevenueCatWebhookRequest.Event(id, "CANCELLATION", memberId,
                List.of(), expirationAtMs, productId, "NORMAL", "GPA.2", "PLAY_STORE", "SANDBOX", cancelReason);
    }

    @Test
    @DisplayName("신규 이벤트 — 구독 행이 없으면 새로 저장한다")
    void newEvent_createsSubscription() {
        when(eventRepository.markProcessed("evt-1")).thenReturn(true);
        when(memberRepository.findById("m1")).thenReturn(Optional.of(member()));
        when(subscriptionRepository.findById("m1")).thenReturn(Optional.empty());

        service.handleWebhookEvent(event("evt-1", "m1", Instant.now().plusSeconds(3600).toEpochMilli()));

        verify(subscriptionRepository).save(any(MemberSubscription.class));
    }

    @Test
    @DisplayName("중복 이벤트 — 멱등 게이트에서 걸러 구독을 건드리지 않는다")
    void duplicateEvent_skipped() {
        when(eventRepository.markProcessed("evt-1")).thenReturn(false);

        service.handleWebhookEvent(event("evt-1", "m1", Instant.now().toEpochMilli()));

        verify(subscriptionRepository, never()).save(any());
        verify(subscriptionRepository, never()).findById(any());
    }

    @Test
    @DisplayName("미등록 app_user_id(익명 ID 등) — 저장하지 않고 스킵한다")
    void unknownMember_skipped() {
        when(eventRepository.markProcessed("evt-1")).thenReturn(true);
        when(memberRepository.findById("anon")).thenReturn(Optional.empty());

        service.handleWebhookEvent(event("evt-1", "anon", Instant.now().toEpochMilli()));

        verify(subscriptionRepository, never()).save(any());
    }

    @Test
    @DisplayName("기존 구독 — EXPIRATION 이벤트의 과거 만료 시각이 반영돼 비활성이 된다")
    void expirationEvent_deactivates() {
        MemberSubscription existing = MemberSubscription.of(
                "m1", "premium", "PLAY_STORE", "SANDBOX", Instant.now().plusSeconds(3600));
        when(eventRepository.markProcessed("evt-2")).thenReturn(true);
        when(memberRepository.findById("m1")).thenReturn(Optional.of(member()));
        when(subscriptionRepository.findById("m1")).thenReturn(Optional.of(existing));

        service.handleWebhookEvent(event("evt-2", "m1", Instant.now().minusSeconds(60).toEpochMilli()));

        assertThat(existing.isActiveAt(Instant.now())).isFalse();
    }

    @Test
    @DisplayName("크레딧 팩 NON_RENEWING_PURCHASE — 구독은 건드리지 않고 PURCHASE 로 크레딧을 지급한다")
    void creditPack_grantsCredits() {
        when(eventRepository.markProcessed("evt-3")).thenReturn(true);
        when(memberRepository.findById("m1")).thenReturn(Optional.of(member()));

        service.handleWebhookEvent(packEvent("evt-3", "m1", "moondeuk_credit_10"));

        verify(creditService).grant("m1", CreditTransactionType.PURCHASE, "rc:evt-3", 10);
        verify(subscriptionRepository, never()).save(any());
        verify(subscriptionRepository, never()).findById(any());
    }

    @Test
    @DisplayName("크레딧 팩 CANCELLATION(환불) — PURCHASE_REVOKE 로 지급량 전량을 회수한다")
    void creditPackRefund_revokesCredits() {
        when(eventRepository.markProcessed("evt-r1")).thenReturn(true);
        when(memberRepository.findById("m1")).thenReturn(Optional.of(member()));

        service.handleWebhookEvent(cancellationEvent("evt-r1", "m1", "moondeuk_credit_10", "CUSTOMER_SUPPORT", null));

        verify(creditService).revoke("m1", CreditTransactionType.PURCHASE_REVOKE, "rc:evt-r1", 10);
        verify(subscriptionRepository, never()).save(any());
        verify(subscriptionRepository, never()).findById(any());
    }

    @Test
    @DisplayName("구독 자동갱신 해지(CANCELLATION cancel_reason=UNSUBSCRIBE) — 기간말까지 접근 유지, 만료 갱신 경로를 탄다")
    void subscriptionUnsubscribe_keepsAccessUntilPeriodEnd() {
        Instant periodEnd = Instant.now().plusSeconds(3600);
        MemberSubscription existing = MemberSubscription.of(
                "m1", "premium", "PLAY_STORE", "SANDBOX", periodEnd);
        when(eventRepository.markProcessed("evt-r2")).thenReturn(true);
        when(memberRepository.findById("m1")).thenReturn(Optional.of(member()));
        when(subscriptionRepository.findById("m1")).thenReturn(Optional.of(existing));

        service.handleWebhookEvent(cancellationEvent(
                "evt-r2", "m1", "moondeuk_basic:monthly", "UNSUBSCRIBE", periodEnd.toEpochMilli()));

        verify(creditService, never()).revoke(any(), any(), any(), org.mockito.ArgumentMatchers.anyInt());
        assertThat(existing.isActiveAt(Instant.now())).isTrue();
    }

    @Test
    @DisplayName("구독 환불(CANCELLATION cancel_reason=CUSTOMER_SUPPORT) — 미래 만료를 무시하고 즉시 비활성화한다")
    void subscriptionRefund_revokesImmediately() {
        MemberSubscription existing = MemberSubscription.of(
                "m1", "premium", "PLAY_STORE", "SANDBOX", Instant.now().plusSeconds(3600));
        when(eventRepository.markProcessed("evt-r3")).thenReturn(true);
        when(memberRepository.findById("m1")).thenReturn(Optional.of(member()));
        when(subscriptionRepository.findById("m1")).thenReturn(Optional.of(existing));

        service.handleWebhookEvent(cancellationEvent(
                "evt-r3", "m1", "moondeuk_basic:monthly", "CUSTOMER_SUPPORT",
                Instant.now().plusSeconds(3600).toEpochMilli()));

        verify(creditService, never()).revoke(any(), any(), any(), org.mockito.ArgumentMatchers.anyInt());
        assertThat(existing.isActiveAt(Instant.now())).isFalse();
    }

    @Test
    @DisplayName("알 수 없는 소모성 상품 — 크레딧을 지급하지 않는다")
    void unknownConsumable_skipped() {
        when(eventRepository.markProcessed("evt-4")).thenReturn(true);
        when(memberRepository.findById("m1")).thenReturn(Optional.of(member()));

        service.handleWebhookEvent(packEvent("evt-4", "m1", "moondeuk_credit_999"));

        verify(creditService, never()).grant(any(), any(), any(), org.mockito.ArgumentMatchers.anyInt());
    }

    @Test
    @DisplayName("크레딧 팩 중복 이벤트 — 멱등 게이트에서 걸러 지급하지 않는다")
    void duplicateCreditPack_skipped() {
        when(eventRepository.markProcessed("evt-3")).thenReturn(false);

        service.handleWebhookEvent(packEvent("evt-3", "m1", "moondeuk_credit_10"));

        verify(creditService, never()).grant(any(), any(), any(), org.mockito.ArgumentMatchers.anyInt());
    }

    // 활성 구독(만료 = now + remainingSeconds)을 가진 회원 m1 에게 이벤트가 도착하는 상황
    private void givenSubscribed(String eventId, long remainingSeconds) {
        when(eventRepository.markProcessed(eventId)).thenReturn(true);
        when(memberRepository.findById("m1")).thenReturn(Optional.of(member()));
        when(subscriptionRepository.findById("m1")).thenReturn(Optional.of(MemberSubscription.of(
                "m1", "premium", "PLAY_STORE", "SANDBOX", Instant.now().plusSeconds(remainingSeconds))));
    }

    private static long msFromNow(long seconds) {
        return Instant.now().plusSeconds(seconds).toEpochMilli();
    }

    // 2026-10 개편 — 구독 혜택은 크레딧 지급이 아니라 무제한 생성(GenerationBillingService 가 프리미엄 무차감).
    // 종전 구독 크레딧 지급·소멸 테스트는 개편으로 삭제했다 — 웹훅은 구독 상태·PostHog·크레딧 팩만 다룬다.
    @Test
    @DisplayName("구독 결제 웹훅(INITIAL_PURCHASE·RENEWAL)은 크레딧을 전혀 건드리지 않는다")
    void subscriptionPaymentEvents_doNotTouchCredits() {
        when(eventRepository.markProcessed("evt-1")).thenReturn(true);
        when(memberRepository.findById("m1")).thenReturn(Optional.of(member()));
        when(subscriptionRepository.findById("m1")).thenReturn(Optional.empty());

        service.handleWebhookEvent(event("evt-1", "m1", msFromNow(30 * 86_400)));

        verifyNoInteractions(creditService);
    }

    @Test
    @DisplayName("RENEWAL 로 만료가 앞으로 옮겨져도 크레딧을 지급하지 않는다")
    void renewal_doesNotTouchCredits() {
        givenSubscribed("evt-r", 3600);

        service.handleWebhookEvent(typedEvent("evt-r", "RENEWAL", msFromNow(30 * 86_400)));

        verifyNoInteractions(creditService);
    }

    @Test
    @DisplayName("EXPIRATION·구독 환불 웹훅도 크레딧을 소멸시키지 않는다 — 잔여 크레딧은 V15 가 이미 영구로 이관했다")
    void expirationAndRefund_doNotTouchCredits() {
        givenSubscribed("evt-e", 3600);
        service.handleWebhookEvent(typedEvent("evt-e", "EXPIRATION", msFromNow(-60)));

        givenSubscribed("evt-f", 3600);
        service.handleWebhookEvent(cancellationEvent(
                "evt-f", "m1", "moondeuk_basic:monthly", "CUSTOMER_SUPPORT", msFromNow(3600)));

        verifyNoInteractions(creditService);
    }

    @Test
    @DisplayName("결제 이벤트 — INITIAL_PURCHASE 는 subscription_started 를 PostHog 에 보낸다")
    void initialPurchase_capturesSubscriptionStarted() {
        when(eventRepository.markProcessed("evt-1")).thenReturn(true);
        when(memberRepository.findById("m1")).thenReturn(Optional.of(member()));
        when(subscriptionRepository.findById("m1")).thenReturn(Optional.empty());

        service.handleWebhookEvent(event("evt-1", "m1", msFromNow(30 * 86_400)));

        verify(analytics).subscriptionStarted("m1", "moondeuk_basic:monthly", "PLAY_STORE", "NORMAL", "SANDBOX");
    }

    @Test
    @DisplayName("결제 이벤트 — RENEWAL 은 subscription_renewed 를 보낸다")
    void renewal_capturesSubscriptionRenewed() {
        givenSubscribed("evt-r", 3600);

        service.handleWebhookEvent(typedEvent("evt-r", "RENEWAL", msFromNow(30 * 86_400)));

        verify(analytics).subscriptionRenewed("m1", "moondeuk_basic:monthly", "PLAY_STORE", "NORMAL", "SANDBOX");
    }

    @Test
    @DisplayName("결제 이벤트 — EXPIRATION 은 subscription_expired(refund=false) 를 보낸다")
    void expiration_capturesSubscriptionExpired() {
        givenSubscribed("evt-e", 3600);

        service.handleWebhookEvent(typedEvent("evt-e", "EXPIRATION", msFromNow(-60)));

        verify(analytics).subscriptionExpired("m1", "moondeuk_basic:monthly", "EXPIRATION", false);
    }

    @Test
    @DisplayName("결제 이벤트 — 구독 환불은 subscription_expired(refund=true) 를 보낸다")
    void subscriptionRefund_capturesExpiredWithRefund() {
        givenSubscribed("evt-f", 3600);

        service.handleWebhookEvent(cancellationEvent(
                "evt-f", "m1", "moondeuk_basic:monthly", "CUSTOMER_SUPPORT", msFromNow(3600)));

        verify(analytics).subscriptionExpired("m1", "moondeuk_basic:monthly", "CANCELLATION", true);
    }

    @Test
    @DisplayName("결제 이벤트 — 자동갱신 해지(UNSUBSCRIBE, 만료 미래)는 아무 이벤트도 보내지 않는다")
    void unsubscribe_capturesNothing() {
        givenSubscribed("evt-u", 3600);

        service.handleWebhookEvent(cancellationEvent(
                "evt-u", "m1", "moondeuk_basic:monthly", "UNSUBSCRIBE", msFromNow(3600)));

        verifyNoInteractions(analytics);
    }

    @Test
    @DisplayName("결제 이벤트 — 크레딧 팩 지급 성공 시에만 credit_pack_purchased 를 보낸다")
    void creditPack_capturesPurchase() {
        when(eventRepository.markProcessed("evt-3")).thenReturn(true);
        when(memberRepository.findById("m1")).thenReturn(Optional.of(member()));
        when(creditService.grant("m1", CreditTransactionType.PURCHASE, "rc:evt-3", 10)).thenReturn(true);

        service.handleWebhookEvent(packEvent("evt-3", "m1", "moondeuk_credit_10"));

        verify(analytics).creditPackPurchased("m1", "moondeuk_credit_10", "PLAY_STORE", "SANDBOX");
    }

    @Test
    @DisplayName("결제 이벤트 — 멱등 게이트에 걸린 재전송은 PostHog 로 중복 집계되지 않는다")
    void duplicateEvent_capturesNothing() {
        when(eventRepository.markProcessed("evt-1")).thenReturn(false);

        service.handleWebhookEvent(typedEvent("evt-1", "INITIAL_PURCHASE", msFromNow(30 * 86_400)));

        verifyNoInteractions(analytics);
    }

    private static Member member() {
        return Member.register(LoginProvider.GOOGLE, "sub", new Email("test@example.com"));
    }
}
