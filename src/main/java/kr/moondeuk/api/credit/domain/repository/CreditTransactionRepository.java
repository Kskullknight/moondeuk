package kr.moondeuk.api.credit.domain.repository;

import kr.moondeuk.api.credit.domain.CreditBucket;
import kr.moondeuk.api.credit.domain.CreditTransaction;
import kr.moondeuk.api.credit.domain.CreditTransactionType;

import java.util.List;

public interface CreditTransactionRepository {

    // (type, refId, bucket) UNIQUE 충돌이면 false — 적립·환불 멱등 게이트
    boolean tryRecord(CreditTransaction transaction);

    // 멱등 검사 없는 기록 — 차감(잡 ID가 매번 새 값)·refId 없는 소멸용
    void record(CreditTransaction transaction);

    // 멱등 키가 이미 기록됐는지 — 기록에 앞서 다른 행(소멸)을 먼저 남겨야 하는 흐름의 사전 게이트
    boolean isRecorded(CreditTransactionType type, String refId, CreditBucket bucket);

    // 한 멱등 키의 버킷별 행 전부 — 잡의 차감 내역(어느 버킷에서 몇 개)을 되읽는다
    List<CreditTransaction> findAllByTypeAndRefId(CreditTransactionType type, String refId);

    long countByMemberIdAndType(String memberId, CreditTransactionType type);

    // 상한 검사용 — 최신 커밋값을 읽는 잠금 count. REPEATABLE READ 스냅샷을 우회해
    // 앞선 트랜잭션이 방금 커밋한 적립까지 반영한다(리뷰 I5).
    long countByMemberIdAndTypeForUpdate(String memberId, CreditTransactionType type);

    // 최신순 limit건
    List<CreditTransaction> findRecent(String memberId, int limit);

    // 방금 적립한 ADMIN_GRANT 행의 id를 얻어 detail을 링크하기 위한 조회 — 단일 버킷 타입에만 쓴다
    // (GENERATION_SPEND·REFUND 는 버킷별 2행이 될 수 있어 findAllByTypeAndRefId 를 쓴다)
    java.util.Optional<CreditTransaction> findByTypeAndRefId(CreditTransactionType type, String refId);
}
