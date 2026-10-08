package kr.moondeuk.api.billing.application;

import kr.moondeuk.api.billing.api.dto.RevenueCatWebhookRequest;
import kr.moondeuk.api.billing.domain.MemberSubscription;
import kr.moondeuk.api.billing.domain.repository.MemberSubscriptionRepository;
import kr.moondeuk.api.billing.domain.repository.RevenueCatEventRepository;
import kr.moondeuk.api.credit.application.CreditService;
import kr.moondeuk.api.credit.domain.CreditTransactionType;
import kr.moondeuk.api.member.domain.repository.MemberRepository;
import kr.moondeuk.api.shared.analytics.PostHogAnalytics;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Optional;
import java.util.Set;

// RevenueCat 웹훅이 구독 상태의 유일한 진실 공급원이다 — 클라이언트 주장(영수증)은 믿지 않는다.
// 구독 상태는 타입을 분기하지 않고 expiration_at_ms만 반영한다: RENEWAL은 만료 연장,
// EXPIRATION은 과거 시각, CANCELLATION(자동갱신 해지)은 만료 유지라 전부 같은 갱신으로 수렴한다.
// 구독 크레딧(DEV-518)은 같은 트랜잭션에서 함께 움직인다 — 결제 이벤트가 만료를 앞으로 옮기면 미사용분 소멸 후
// 새 기간분 지급, 만료가 현재 이전이면(EXPIRATION·환불) 소멸. 해지·연장·유예는 크레딧을 건드리지 않는다.
// 소모성 크레딧 팩(NON_RENEWING_PURCHASE, product_id = app.billing.credit-pack.product-id)은
// 만료가 없으므로 별도 분기로 CreditService.grant 를 태운다 — (PURCHASE, "rc:"+event.id) 가 2차 멱등 키.
@Slf4j
@Service
@RequiredArgsConstructor
public class SubscriptionService {

    private static final String DEFAULT_ENTITLEMENT = "premium";
    private static final String NON_RENEWING_PURCHASE = "NON_RENEWING_PURCHASE";
    private static final String CANCELLATION = "CANCELLATION";
    // 결제가 일어난 이벤트만 구독 크레딧을 지급한다 — 결제 없이 만료만 늘어나는 이벤트(SUBSCRIPTION_EXTENDED,
    // 청구 유예 등)는 구독 상태만 갱신한다(2026-09-21 사용자 확정: 결제 1회 = 지급 1회).
    private static final Set<String> PAYMENT_EVENTS = Set.of("INITIAL_PURCHASE", "RENEWAL");
    // 환불은 CANCELLATION + cancel_reason=CUSTOMER_SUPPORT로 도착한다. 자동갱신 해지(UNSUBSCRIBE)와 달리
    // 미래 만료값을 그대로 실어 보내므로, 만료를 그대로 반영하면 환불 후에도 기간말까지 프리미엄이 유지된다.
    private static final String REFUND_CANCEL_REASON = "CUSTOMER_SUPPORT";

    private final RevenueCatEventRepository eventRepository;
    private final MemberSubscriptionRepository subscriptionRepository;
    private final MemberRepository memberRepository;
    private final CreditService creditService;
    private final BillingProperties properties;
    private final PostHogAnalytics analytics;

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
        // 소모성 팩의 CANCELLATION은 환불에서만 발생한다(구독의 CANCELLATION은 상품이 달라 여기 안 걸린다).
        // 만료 정보가 없는 이벤트라 반드시 expiration 검사보다 먼저 분기해야 한다.
        if (CANCELLATION.equals(event.type()) && isCreditPack(event.productId())) {
            revokeCreditPack(event);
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
        // 구독 환불은 즉시 회수한다 — 페이로드의 미래 만료값을 무시하고 현재 시각으로 만료시킨다(DEV-443, 리뷰 F1).
        Instant now = Instant.now();
        Instant expiresAt = isSubscriptionRefund(event)
                ? now
                : Instant.ofEpochMilli(event.expirationAtMs());

        Optional<MemberSubscription> existing = subscriptionRepository.findById(event.appUserId());
        applySubscriptionCredit(event, existing.map(MemberSubscription::getExpiresAt).orElse(null), expiresAt, now);
        existing.ifPresentOrElse(
                subscription -> subscription.update(entitlement, event.store(), event.environment(), expiresAt),
                () -> subscriptionRepository.save(MemberSubscription.of(
                        event.appUserId(), entitlement, event.store(), event.environment(), expiresAt)));
        log.info("구독 상태 갱신: member={}, type={}, expiresAt={}", event.appUserId(), event.type(), expiresAt);
        captureSubscriptionEvent(event, expiresAt, now);
    }

    // 결제 퍼널 정본 이벤트 (페이월 계측) — 전환은 subscription_started, 유지는 renewed, 해지·환불·만료는 expired.
    // 웹훅이 멱등 게이트를 통과한 뒤에만 호출되므로 재전송으로 중복 집계되지 않는다.
    private void captureSubscriptionEvent(RevenueCatWebhookRequest.Event event, Instant expiresAt, Instant now) {
        if (!expiresAt.isAfter(now)) {
            analytics.subscriptionExpired(
                    event.appUserId(), event.productId(), event.type(), isSubscriptionRefund(event));
            return;
        }
        if ("INITIAL_PURCHASE".equals(event.type())) {
            analytics.subscriptionStarted(
                    event.appUserId(), event.productId(), event.store(), event.periodType(), event.environment());
        } else if ("RENEWAL".equals(event.type())) {
            analytics.subscriptionRenewed(
                    event.appUserId(), event.productId(), event.store(), event.periodType(), event.environment());
        }
    }

    // 구독 크레딧 지급·소멸 — 구독 상태 갱신과 같은 트랜잭션이라 둘이 어긋나지 않는다.
    // 해지(UNSUBSCRIBE)는 만료가 미래 그대로라 어느 분기에도 안 걸린다 — 기간 말까지 쓰고 EXPIRATION 에서 소멸
    // (2026-09-21 사용자 확정). 만료 웹훅이 누락돼도 차감 시점 안전망(GenerationBillingService)이 소멸시킨다.
    private void applySubscriptionCredit(RevenueCatWebhookRequest.Event event, Instant previousExpiresAt,
                                         Instant expiresAt, Instant now) {
        String refId = "rc:" + event.id();
        if (!expiresAt.isAfter(now)) {
            int expired = creditService.expireSubscription(event.appUserId(), refId);
            log.info("구독 크레딧 소멸: member={}, type={}, expired={}", event.appUserId(), event.type(), expired);
            return;
        }
        if (PAYMENT_EVENTS.contains(event.type()) && isAdvanced(previousExpiresAt, expiresAt)) {
            int credits = properties.subscription().monthlyCredits();
            boolean granted = creditService.renewSubscription(event.appUserId(), refId, credits);
            log.info("구독 크레딧 지급: member={}, type={}, credits={}, granted={}",
                    event.appUserId(), event.type(), credits, granted);
        }
    }

    // 새 결제 주기인지 — 만료가 기존보다 뒤로 갔을 때만. 저장된 만료는 초 단위(timestamp)로 반올림돼 있어
    // 같은 만료값의 재수신이 밀리초 차이로 "전진"으로 보이지 않게 1초 여유를 둔다.
    private boolean isAdvanced(Instant previousExpiresAt, Instant expiresAt) {
        return previousExpiresAt == null
                || expiresAt.getEpochSecond() > previousExpiresAt.getEpochSecond() + 1;
    }

    // 크레딧 팩 — 소모성이라 구독 행은 건드리지 않는다.
    private void grantCreditPack(RevenueCatWebhookRequest.Event event) {
        if (!isCreditPack(event.productId())) {
            log.warn("알 수 없는 소모성 상품 RevenueCat 이벤트 스킵: id={}, product={}", event.id(), event.productId());
            return;
        }
        BillingProperties.CreditPackProperties pack = properties.creditPack();
        boolean granted = creditService.grant(
                event.appUserId(), CreditTransactionType.PURCHASE, "rc:" + event.id(), pack.credits());
        log.info("크레딧 팩 지급: member={}, product={}, credits={}, granted={}",
                event.appUserId(), event.productId(), pack.credits(), granted);
        if (granted) {
            analytics.creditPackPurchased(
                    event.appUserId(), event.productId(), event.store(), event.environment());
        }
    }

    // 팩 환불 회수(약관 제5조의4④ ⓑ, DEV-443) — 지급량 전량 회수. 이미 사용해 잔액이 부족하면
    // 음수로 내려가고 부족분은 이후 지급분이 상쇄한다. 환불 금액 자체는 Google Play가 처리한다.
    private void revokeCreditPack(RevenueCatWebhookRequest.Event event) {
        BillingProperties.CreditPackProperties pack = properties.creditPack();
        boolean revoked = creditService.revoke(
                event.appUserId(), CreditTransactionType.PURCHASE_REVOKE, "rc:" + event.id(), pack.credits());
        log.info("크레딧 팩 환불 회수: member={}, product={}, credits={}, revoked={}",
                event.appUserId(), event.productId(), pack.credits(), revoked);
    }

    private boolean isSubscriptionRefund(RevenueCatWebhookRequest.Event event) {
        return CANCELLATION.equals(event.type()) && REFUND_CANCEL_REASON.equals(event.cancelReason());
    }

    private boolean isCreditPack(String productId) {
        BillingProperties.CreditPackProperties pack = properties.creditPack();
        return pack != null && pack.productId() != null && pack.productId().equals(productId);
    }

    public boolean isPremium(String memberId) {
        return subscriptionRepository.findById(memberId)
                .map(subscription -> subscription.isActiveAt(Instant.now()))
                .orElse(false);
    }
}
