package kr.moondeuk.api.invite.application;

// 귀속 트랜잭션 안에서 발행 — 동기 리스너(크레딧 보상)가 귀속 기록과 원자적으로 묶인다.
public record InviteRedeemedEvent(String inviterMemberId, String inviteeMemberId, Long redemptionId) {
}
