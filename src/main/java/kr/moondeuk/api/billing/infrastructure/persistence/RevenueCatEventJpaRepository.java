package kr.moondeuk.api.billing.infrastructure.persistence;

import kr.moondeuk.api.billing.domain.RevenueCatEvent;
import org.springframework.data.jpa.repository.JpaRepository;

public interface RevenueCatEventJpaRepository extends JpaRepository<RevenueCatEvent, String> {
}
