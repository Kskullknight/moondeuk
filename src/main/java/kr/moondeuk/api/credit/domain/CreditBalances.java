package kr.moondeuk.api.credit.domain;

// 버킷별 잔액 스냅샷. purchased 는 팩 환불 회수(PURCHASE_REVOKE)로 음수가 될 수 있다.
public record CreditBalances(int subscription, int purchased) {

    public static final CreditBalances ZERO = new CreditBalances(0, 0);

    public int total() {
        return subscription + purchased;
    }

    // 차감 가능한 양 — 음수 purchased(회수 부채)가 구독 크레딧 사용을 막지 않는다.
    public int spendable() {
        return subscription + Math.max(purchased, 0);
    }
}
