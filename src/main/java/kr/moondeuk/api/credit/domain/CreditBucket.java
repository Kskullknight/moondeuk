package kr.moondeuk.api.credit.domain;

public enum CreditBucket {
    SUBSCRIPTION,   // 구독 크레딧 — 결제 주기마다 지급, 이월 없음(갱신·만료 시 소멸)
    PURCHASED       // 유효기간 없는 크레딧 — 팩 구매·가입·초대 보상
}
