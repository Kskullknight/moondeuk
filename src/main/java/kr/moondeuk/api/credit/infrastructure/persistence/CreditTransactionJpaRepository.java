package kr.moondeuk.api.credit.infrastructure.persistence;

import kr.moondeuk.api.credit.domain.CreditBucket;
import kr.moondeuk.api.credit.domain.CreditTransaction;
import kr.moondeuk.api.credit.domain.CreditTransactionType;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;

public interface CreditTransactionJpaRepository extends JpaRepository<CreditTransaction, Long> {

    boolean existsByTypeAndRefIdAndBucket(CreditTransactionType type, String refId, CreditBucket bucket);

    List<CreditTransaction> findAllByTypeAndRefId(CreditTransactionType type, String refId);

    long countByMemberIdAndType(String memberId, CreditTransactionType type);

    // 잠금 count — FOR UPDATE 로 최신 커밋값을 읽어 REPEATABLE READ 스냅샷의 낡은 값을 우회한다.
    // type 은 VARCHAR 저장이라 name() 문자열을 넘긴다.
    @Query(value = "SELECT COUNT(*) FROM credit_transaction WHERE member_id = :memberId AND type = :type FOR UPDATE",
            nativeQuery = true)
    long countByMemberIdAndTypeForUpdate(@Param("memberId") String memberId, @Param("type") String type);

    @Query("select t from CreditTransaction t where t.memberId = :memberId order by t.id desc")
    List<CreditTransaction> findRecent(@Param("memberId") String memberId, Pageable pageable);

    void deleteAllByMemberId(String memberId);

    java.util.Optional<CreditTransaction> findByTypeAndRefId(CreditTransactionType type, String refId);
}
