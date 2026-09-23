package kr.moondeuk.api.credit.infrastructure.persistence;

import kr.moondeuk.api.credit.domain.CreditBucket;
import kr.moondeuk.api.credit.domain.CreditTransaction;
import kr.moondeuk.api.credit.domain.CreditTransactionType;
import kr.moondeuk.api.credit.domain.repository.CreditTransactionRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
@RequiredArgsConstructor
public class JpaCreditTransactionRepository implements CreditTransactionRepository {

    private final CreditTransactionJpaRepository jpa;

    @Override
    public boolean tryRecord(CreditTransaction transaction) {
        // 이미 지급된 키는 예외 없이 걸러낸다 — flush에서 UNIQUE 충돌을 내면 호출측(가입·귀속)
        // 트랜잭션이 rollback-only로 마킹돼 본 작업까지 무산된다. 예외 catch는 exists 검사를
        // 통과한 동시 실행 race의 최종 방어선일 뿐이다 (markProcessed와 같은 패턴).
        if (isRecorded(transaction.getType(), transaction.getRefId(), transaction.getBucket())) {
            return false;
        }
        try {
            jpa.save(transaction);
            return true;
        } catch (DataIntegrityViolationException e) {
            return false;
        }
    }

    @Override
    public void record(CreditTransaction transaction) {
        jpa.save(transaction);
    }

    @Override
    public boolean isRecorded(CreditTransactionType type, String refId, CreditBucket bucket) {
        return jpa.existsByTypeAndRefIdAndBucket(type, refId, bucket);
    }

    @Override
    public List<CreditTransaction> findAllByTypeAndRefId(CreditTransactionType type, String refId) {
        return jpa.findAllByTypeAndRefId(type, refId);
    }

    @Override
    public long countByMemberIdAndType(String memberId, CreditTransactionType type) {
        return jpa.countByMemberIdAndType(memberId, type);
    }

    @Override
    public long countByMemberIdAndTypeForUpdate(String memberId, CreditTransactionType type) {
        return jpa.countByMemberIdAndTypeForUpdate(memberId, type.name());
    }

    @Override
    public List<CreditTransaction> findRecent(String memberId, int limit) {
        return jpa.findRecent(memberId, PageRequest.of(0, limit));
    }

    @Override
    public java.util.Optional<CreditTransaction> findByTypeAndRefId(CreditTransactionType type, String refId) {
        return jpa.findByTypeAndRefId(type, refId);
    }
}
