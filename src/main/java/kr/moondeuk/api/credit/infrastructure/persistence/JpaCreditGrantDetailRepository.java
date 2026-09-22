package kr.moondeuk.api.credit.infrastructure.persistence;

import kr.moondeuk.api.credit.domain.CreditGrantDetail;
import kr.moondeuk.api.credit.domain.PendingAnnouncement;
import kr.moondeuk.api.credit.domain.repository.CreditGrantDetailRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.List;

@Repository
@RequiredArgsConstructor
public class JpaCreditGrantDetailRepository implements CreditGrantDetailRepository {

    private final CreditGrantDetailJpaRepository jpa;

    @Override
    public void save(CreditGrantDetail detail) {
        jpa.save(detail);
    }

    @Override
    public List<PendingAnnouncement> findPending(String memberId) {
        return jpa.findPending(memberId);
    }

    @Override
    public int acknowledge(String memberId, List<Long> ids, Instant now) {
        if (ids.isEmpty()) {
            return 0;
        }
        return jpa.acknowledge(memberId, ids, now);
    }
}
