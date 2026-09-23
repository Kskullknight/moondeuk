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

    // deprecated — 구독 크레딧을 종전 월쿼터 게이지 형태로 보여준다(remaining = 구독 크레딧 잔액). 무료 회원은 null.
    public record MonthlyQuota(int limit, int used, int remaining) {
    }

    public static EntitlementResponse from(Entitlement entitlement) {
        int subscription = entitlement.credit().subscription();
        int purchased = entitlement.credit().purchased();
        return new EntitlementResponse(
                entitlement.premium() ? "premium" : "free",
                new Credit(purchased, subscription, purchased, entitlement.credit().total()),
                entitlement.premium() ? legacyQuota(entitlement.monthlyCredits(), subscription) : null);
    }

    // 정산 환불이 새 기간 잔액에 얹히면 잔액이 지급량을 넘을 수 있다 — 게이지가 음수 used 를 내지 않게 막는다.
    private static MonthlyQuota legacyQuota(int monthlyCredits, int subscription) {
        int limit = Math.max(monthlyCredits, subscription);
        return new MonthlyQuota(limit, limit - subscription, subscription);
    }
}
