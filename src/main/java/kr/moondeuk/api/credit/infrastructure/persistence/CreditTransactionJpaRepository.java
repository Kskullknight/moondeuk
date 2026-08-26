package kr.moondeuk.api.credit.infrastructure.persistence;

import kr.moondeuk.api.credit.domain.CreditTransaction;
import kr.moondeuk.api.credit.domain.CreditTransactionType;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;

public interface CreditTransactionJpaRepository extends JpaRepository<CreditTransaction, Long> {

    boolean existsByTypeAndRefId(CreditTransactionType type, String refId);

    long countByMemberIdAndType(String memberId, CreditTransactionType type);

    @Query("select t from CreditTransaction t where t.memberId = :memberId order by t.id desc")
    List<CreditTransaction> findRecent(@Param("memberId") String memberId, Pageable pageable);

    void deleteAllByMemberId(String memberId);
}
