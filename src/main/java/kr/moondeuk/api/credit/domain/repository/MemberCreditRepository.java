package kr.moondeuk.api.credit.domain.repository;

public interface MemberCreditRepository {

    // 행 없으면 0
    int balanceOf(String memberId);

    // 원자적 upsert(+) — 행이 없으면 생성
    void add(String memberId, int amount);

    // balance >= amount일 때만 차감. 성공 여부 반환 — 동시 요청에도 음수 잔액 불가.
    boolean trySpend(String memberId, int amount);
}
