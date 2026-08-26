package kr.moondeuk.api.billing.application;

import kr.moondeuk.api.billing.api.dto.RevenueCatWebhookRequest;
import kr.moondeuk.api.billing.domain.MemberSubscription;
import kr.moondeuk.api.billing.domain.repository.MemberSubscriptionRepository;
import kr.moondeuk.api.billing.domain.repository.RevenueCatEventRepository;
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
    private final SubscriptionService service =
            new SubscriptionService(eventRepository, subscriptionRepository, memberRepository);

    private static RevenueCatWebhookRequest.Event event(String id, String memberId, Long expirationAtMs) {
        return new RevenueCatWebhookRequest.Event(id, "INITIAL_PURCHASE", memberId,
                List.of("premium"), expirationAtMs, "PLAY_STORE", "SANDBOX");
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

    private static Member member() {
        return Member.register(LoginProvider.GOOGLE, "sub", new Email("test@example.com"));
    }
}
