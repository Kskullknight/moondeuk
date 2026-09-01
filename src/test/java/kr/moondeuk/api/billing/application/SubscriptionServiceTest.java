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
import static org.mockito.Mockito.when;

class SubscriptionServiceTest {

    private final RevenueCatEventRepository eventRepository = mock(RevenueCatEventRepository.class);
    private final MemberSubscriptionRepository subscriptionRepository = mock(MemberSubscriptionRepository.class);
    private final MemberRepository memberRepository = mock(MemberRepository.class);
    private final CreditService creditService = mock(CreditService.class);
    private final BillingProperties properties = new BillingProperties(
            new BillingProperties.RevenueCatProperties("token", null),
            new BillingProperties.QuotaProperties(10),
            new BillingProperties.CreditPackProperties("moondeuk_credit_10", 10));
    private final SubscriptionService service =
            new SubscriptionService(eventRepository, subscriptionRepository, memberRepository, creditService, properties);

    private static RevenueCatWebhookRequest.Event event(String id, String memberId, Long expirationAtMs) {
        return new RevenueCatWebhookRequest.Event(id, "INITIAL_PURCHASE", memberId,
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

    private static Member member() {
        return Member.register(LoginProvider.GOOGLE, "sub", new Email("test@example.com"));
    }
}
