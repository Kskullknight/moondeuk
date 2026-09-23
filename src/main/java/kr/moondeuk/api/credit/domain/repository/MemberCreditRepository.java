package kr.moondeuk.api.credit.domain.repository;

import kr.moondeuk.api.credit.domain.CreditBalances;
import kr.moondeuk.api.credit.domain.CreditBucket;

public interface MemberCreditRepository {

    // 행 없으면 0/0
    CreditBalances balancesOf(String memberId);

    // 회원 행을 배타 잠금하고(없으면 생성) 최신 커밋 잔액을 읽는다 — 읽고-판단하고-쓰는 흐름(버킷 배분·소멸)의 시작점.
    CreditBalances lockBalances(String memberId);

    // 원자적 upsert(±) — 행이 없으면 생성. 음수 amount 는 회수·소멸용으로 조건 없이 내린다.
    void add(String memberId, CreditBucket bucket, int amount);

    // 두 버킷 모두 충분할 때만 차감. 성공 여부 반환 — 동시 요청에도 잔액 초과 차감 불가.
    boolean trySpend(String memberId, int subscription, int purchased);

    // 회원 크레딧 행에 배타 잠금을 걸어 같은 회원의 동시 적립을 직렬화한다(행 없으면 생성).
    // 상한 검사(count) 전에 호출해 검사-후-지급 사이의 race를 막는다.
    void lockRow(String memberId);
}
