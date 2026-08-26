package kr.moondeuk.api.credit.domain.repository;

import kr.moondeuk.api.credit.domain.CreditTransaction;
import kr.moondeuk.api.credit.domain.CreditTransactionType;

import java.util.List;

public interface CreditTransactionRepository {

    // (type, refId) UNIQUE 충돌이면 false — 적립 멱등 게이트
    boolean tryRecord(CreditTransaction transaction);

    // 멱등 키 없는 기록(차감용)
    void record(CreditTransaction transaction);

    long countByMemberIdAndType(String memberId, CreditTransactionType type);

    // 최신순 limit건
    List<CreditTransaction> findRecent(String memberId, int limit);
}
