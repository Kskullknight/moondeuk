package kr.moondeuk.api.billing.domain;

// 생성 요청 시점의 과금 방식 스냅샷 — 잡 진행 중 구독 상태가 바뀌어도 정산은 시작 시점 방식을 따른다.
public enum ChargeMethod {
    QUOTA,  // 구독 회원 — 월쿼터 (성공 파일만 사후 적립)
    CREDIT  // 무료 회원 — 크레딧 선차감 (실패 파일 사후 환불)
}
