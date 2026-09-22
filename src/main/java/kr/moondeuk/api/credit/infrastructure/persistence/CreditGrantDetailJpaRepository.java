package kr.moondeuk.api.credit.infrastructure.persistence;

import kr.moondeuk.api.credit.domain.CreditGrantDetail;
import kr.moondeuk.api.credit.domain.PendingAnnouncement;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;

public interface CreditGrantDetailJpaRepository extends JpaRepository<CreditGrantDetail, Long> {

    @Query("select new kr.moondeuk.api.credit.domain.PendingAnnouncement("
            + "d.creditTransactionId, t.amount, d.reasonCode, d.displayMessage, t.createdAt) "
            + "from CreditGrantDetail d, CreditTransaction t "
            + "where t.id = d.creditTransactionId and t.memberId = :memberId "
            + "and d.displayMessage is not null and d.acknowledgedAt is null "
            + "order by d.creditTransactionId desc")
    List<PendingAnnouncement> findPending(@Param("memberId") String memberId);

    @Modifying
    @Query("update CreditGrantDetail d set d.acknowledgedAt = :now "
            + "where d.acknowledgedAt is null and d.creditTransactionId in "
            + "(select t.id from CreditTransaction t where t.memberId = :memberId and t.id in :ids)")
    int acknowledge(@Param("memberId") String memberId, @Param("ids") List<Long> ids,
                    @Param("now") Instant now);
}
