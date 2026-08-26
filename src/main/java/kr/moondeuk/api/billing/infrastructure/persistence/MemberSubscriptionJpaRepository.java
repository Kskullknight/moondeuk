package kr.moondeuk.api.billing.infrastructure.persistence;

import kr.moondeuk.api.billing.domain.MemberSubscription;
import org.springframework.data.jpa.repository.JpaRepository;

public interface MemberSubscriptionJpaRepository extends JpaRepository<MemberSubscription, String> {
}
