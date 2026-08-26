package kr.moondeuk.api.billing.infrastructure.persistence;

import kr.moondeuk.api.billing.domain.MemberSubscription;
import kr.moondeuk.api.billing.domain.repository.MemberSubscriptionRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;

import java.util.Optional;

@Repository
@RequiredArgsConstructor
public class JpaMemberSubscriptionRepository implements MemberSubscriptionRepository {

    private final MemberSubscriptionJpaRepository jpa;

    @Override
    public Optional<MemberSubscription> findById(String memberId) {
        return jpa.findById(memberId);
    }

    @Override
    public MemberSubscription save(MemberSubscription subscription) {
        return jpa.save(subscription);
    }
}
