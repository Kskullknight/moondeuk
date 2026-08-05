package kr.moondeuk.api.member.application;

// 신규 회원이 만들어진 시점(첫 로그인 자동 가입)에만 발행된다 — 재로그인·탈퇴 유예 복구는 제외.
// 가입 시 1회성 초기화(예시 폴더 시드 DEV-394 등)가 이 이벤트를 구독한다. 동기(@EventListener)
// 리스너는 로그인 트랜잭션 안에서 실행되므로 회원 생성과 초기화가 원자적으로 묶인다.
public record MemberRegisteredEvent(String memberId) {
}
