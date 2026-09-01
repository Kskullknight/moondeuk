package kr.moondeuk.api.billing.infrastructure.persistence;

import kr.moondeuk.api.billing.domain.RevenueCatEvent;
import kr.moondeuk.api.billing.domain.repository.RevenueCatEventRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Repository;

@Repository
@RequiredArgsConstructor
public class JpaRevenueCatEventRepository implements RevenueCatEventRepository {

    private final RevenueCatEventJpaRepository jpa;

    @Override
    public boolean markProcessed(String eventId) {
        if (jpa.existsById(eventId)) {
            return false;
        }
        try {
            jpa.save(RevenueCatEvent.received(eventId));
            return true;
        } catch (DataIntegrityViolationException e) {
            // 동시 재전송이 exists 검사를 통과해도 PK 충돌로 걸러진다
            return false;
        }
    }
}
