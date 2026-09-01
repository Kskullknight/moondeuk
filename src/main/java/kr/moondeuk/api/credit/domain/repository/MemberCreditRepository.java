package kr.moondeuk.api.credit.domain.repository;

public interface MemberCreditRepository {

    // 행 없으면 0
    int balanceOf(String memberId);

    // 원자적 upsert(+) — 행이 없으면 생성
    void add(String memberId, int amount);

    // balance >= amount일 때만 차감. 성공 여부 반환 — 동시 요청에도 음수 잔액 불가.
    boolean trySpend(String memberId, int amount);

    // 회원 크레딧 행에 배타 잠금을 걸어 같은 회원의 동시 적립을 직렬화한다(행 없으면 생성).
    // 상한 검사(count) 전에 호출해 검사-후-지급 사이의 race를 막는다.
    void lockRow(String memberId);
}
