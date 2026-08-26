package kr.moondeuk.api.billing.application;

import kr.moondeuk.api.billing.api.dto.RevenueCatWebhookRequest;
import kr.moondeuk.api.billing.domain.MemberSubscription;
import kr.moondeuk.api.billing.domain.repository.MemberSubscriptionRepository;
import kr.moondeuk.api.billing.domain.repository.RevenueCatEventRepository;
import kr.moondeuk.api.credit.application.CreditService;
import kr.moondeuk.api.credit.domain.CreditTransactionType;
import kr.moondeuk.api.member.domain.repository.MemberRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;

// RevenueCat 웹훅이 구독 상태의 유일한 진실 공급원이다 — 클라이언트 주장(영수증)은 믿지 않는다.
// 구독 이벤트는 타입을 분기하지 않고 expiration_at_ms만 반영한다: RENEWAL은 만료 연장,
// EXPIRATION은 과거 시각, CANCELLATION(자동갱신 해지)은 만료 유지라 전부 같은 갱신으로 수렴한다.
// 소모성 크레딧 팩(NON_RENEWING_PURCHASE, product_id = app.billing.credit-pack.product-id)은
// 만료가 없으므로 별도 분기로 CreditService.grant 를 태운다 — (PURCHASE, "rc:"+event.id) 가 2차 멱등 키.
@Slf4j
@Service
@RequiredArgsConstructor
public class SubscriptionService {

    private static final String DEFAULT_ENTITLEMENT = "premium";
    private static final String NON_RENEWING_PURCHASE = "NON_RENEWING_PURCHASE";

    private final RevenueCatEventRepository eventRepository;
    private final MemberSubscriptionRepository subscriptionRepository;
    private final MemberRepository memberRepository;
    private final CreditService creditService;
    private final BillingProperties properties;

    @Transactional
    public void handleWebhookEvent(RevenueCatWebhookRequest.Event event) {
        if (event == null || event.id() == null) {
            log.warn("RevenueCat 웹훅에 event.id가 없어 무시합니다.");
            return;
        }
        if (!eventRepository.markProcessed(event.id())) {
            log.info("이미 처리한 RevenueCat 이벤트 재전송 스킵: {}", event.id());
            return;
        }
        if (event.appUserId() == null) {
            log.info("app_user_id 없는 RevenueCat 이벤트 스킵: id={}, type={}", event.id(), event.type());
            return;
        }
        // 앱이 로그인 전 익명 ID($RCAnonymousID:...)로 구매하면 회원 매칭이 불가능하다 —
        // 클라이언트는 반드시 로그인 후 memberId로 Purchases.logIn 해야 한다.
        if (memberRepository.findById(event.appUserId()).isEmpty()) {
            log.warn("RevenueCat app_user_id가 회원과 매칭되지 않습니다: {}", event.appUserId());
            return;
        }
        if (NON_RENEWING_PURCHASE.equals(event.type())) {
            grantCreditPack(event);
            return;
        }
        // TRANSFER 등 만료 정보가 없는 이벤트는 구독 상태에 반영할 것이 없다
        if (event.expirationAtMs() == null) {
            log.info("구독 만료 정보가 없는 RevenueCat 이벤트 스킵: id={}, type={}", event.id(), event.type());
            return;
        }

        String entitlement = (event.entitlementIds() == null || event.entitlementIds().isEmpty())
                ? DEFAULT_ENTITLEMENT
                : event.entitlementIds().getFirst();
        Instant expiresAt = Instant.ofEpochMilli(event.expirationAtMs());

        subscriptionRepository.findById(event.appUserId()).ifPresentOrElse(
                subscription -> subscription.update(entitlement, event.store(), event.environment(), expiresAt),
                () -> subscriptionRepository.save(MemberSubscription.of(
                        event.appUserId(), entitlement, event.store(), event.environment(), expiresAt)));
        log.info("구독 상태 갱신: member={}, type={}, expiresAt={}", event.appUserId(), event.type(), expiresAt);
    }

    // 크레딧 팩 — 소모성이라 구독 행은 건드리지 않는다. 환불(CANCELLATION)은 소모성에 대해
    // 별도 회수하지 않는다(이미 쓴 크레딧은 회수 불가, 미사용분 회수는 정책 미확정).
    private void grantCreditPack(RevenueCatWebhookRequest.Event event) {
        BillingProperties.CreditPackProperties pack = properties.creditPack();
        if (pack == null || pack.productId() == null || !pack.productId().equals(event.productId())) {
            log.warn("알 수 없는 소모성 상품 RevenueCat 이벤트 스킵: id={}, product={}", event.id(), event.productId());
            return;
        }
        boolean granted = creditService.grant(
                event.appUserId(), CreditTransactionType.PURCHASE, "rc:" + event.id(), pack.credits());
        log.info("크레딧 팩 지급: member={}, product={}, credits={}, granted={}",
                event.appUserId(), event.productId(), pack.credits(), granted);
    }

    public boolean isPremium(String memberId) {
        return subscriptionRepository.findById(memberId)
                .map(subscription -> subscription.isActiveAt(Instant.now()))
                .orElse(false);
    }
}
