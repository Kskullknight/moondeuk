package kr.moondeuk.api.credit.domain;

public enum CreditTransactionType {
    SIGNUP,             // 가입 보너스
    INVITE_INVITEE,     // 초대 귀속 — 피초대자 보상
    INVITE_INVITER,     // 초대 귀속 — 초대자 보상(상한 있음)
    GENERATION_SPEND,   // 퀴즈 생성 차감(파일당 1, 버킷별 1행, refId = "job:" + jobId)
    GENERATION_REFUND,  // 생성 실패 파일 환불(차감된 버킷으로 복귀, refId = "job:" + jobId)
    PURCHASE,           // 크레딧 팩 구매(RevenueCat 웹훅, refId = "rc:" + event.id)
    PURCHASE_REVOKE,    // 크레딧 팩 환불 회수(약관 제5조의4④ — 전액 환불 + 지급 크레딧 전량 회수, refId = "rc:" + event.id)
    ADMIN_GRANT,        // 관리자 수동 증정(감사 선물·보상·이벤트)
    SUBSCRIPTION_GRANT, // 구독 크레딧 지급(RevenueCat 결제 웹훅, refId = "rc:" + event.id) — 2026-10 개편으로 신규 발생 없음(이력 보존용)
    SUBSCRIPTION_EXPIRE, // 구독 크레딧 소멸 — 갱신 직전 미사용분·만료·환불(약관 제5조의2② 이월 없음)
    POLICY_CONVERSION   // 크레딧 정책 개편 전환 지급(2026-10 토큰 비례 개편: 잔액 ×10, refId = memberId — V15)
}
