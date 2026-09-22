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

    // 상한 검사용 — 최신 커밋값을 읽는 잠금 count. REPEATABLE READ 스냅샷을 우회해
    // 앞선 트랜잭션이 방금 커밋한 적립까지 반영한다(리뷰 I5).
    long countByMemberIdAndTypeForUpdate(String memberId, CreditTransactionType type);

    // 최신순 limit건
    List<CreditTransaction> findRecent(String memberId, int limit);

    // 방금 적립한 ADMIN_GRANT 행의 id를 얻어 detail을 링크하기 위한 조회
    java.util.Optional<CreditTransaction> findByTypeAndRefId(CreditTransactionType type, String refId);
}
