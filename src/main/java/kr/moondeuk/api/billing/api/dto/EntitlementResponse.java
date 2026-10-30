package kr.moondeuk.api.billing.api.dto;

import kr.moondeuk.api.billing.application.EntitlementService.Entitlement;

// 하위 호환(DEV-518): 출시된 앱은 credit.balance 와 monthlyQuota 를 그대로 읽고 강제 업데이트 장치가 없다 —
// Android 는 balance 가 없으면 0 으로 읽어 무료 회원의 생성을 클라이언트 게이트에서 막고, iOS 는 디코딩이 실패한다.
// 그래서 두 필드를 종전 의미 그대로 유지한다. 클라이언트가 credit.{subscription, purchased, total} 로 옮긴 뒤 제거한다.
public record EntitlementResponse(String tier, Credit credit, MonthlyQuota monthlyQuota) {

    // subscription: 구독 크레딧(이번 결제 주기분, 이월 없음) / purchased: 유효기간 없는 크레딧(팩·가입·초대)
    // balance(deprecated): 종전 의미 = 유효기간 없는 크레딧. purchased 와 같은 값이다.
    public record Credit(int balance, int subscription, int purchased, int total) {
    }

    // deprecated — 종전 월쿼터 게이지. 2026-10 개편(프리미엄 무제한·구독 크레딧 폐지)으로 의미가 없다.
    // 그래도 프리미엄엔 0 게이지를 채운다 — Android(1.5.0·2.0)는 "premium && monthlyQuota != null" 일 때만
    // 구독 화면을 그려서, null 이면 구독자에게 무료 화면(구매 유도)이 뜬다. 무료 회원은 종전대로 null.
    public record MonthlyQuota(int limit, int used, int remaining) {
    }

    private static final MonthlyQuota PREMIUM_PLACEHOLDER = new MonthlyQuota(0, 0, 0);

    public static EntitlementResponse from(Entitlement entitlement) {
        int subscription = entitlement.credit().subscription();
        int purchased = entitlement.credit().purchased();
        return new EntitlementResponse(
                entitlement.premium() ? "premium" : "free",
                new Credit(purchased, subscription, purchased, entitlement.credit().total()),
                entitlement.premium() ? PREMIUM_PLACEHOLDER : null);
    }
}
