package kr.moondeuk.api.credit.domain;

public enum CreditTransactionType {
    SIGNUP,             // 가입 보너스
    INVITE_INVITEE,     // 초대 귀속 — 피초대자 보상
    INVITE_INVITER,     // 초대 귀속 — 초대자 보상(상한 있음)
    GENERATION_SPEND,   // 퀴즈 생성 차감(파일당 1)
    GENERATION_REFUND,  // 생성 실패 파일 환불
    PURCHASE            // 크레딧 팩 구매(RevenueCat 웹훅, refId = "rc:" + event.id)
}
