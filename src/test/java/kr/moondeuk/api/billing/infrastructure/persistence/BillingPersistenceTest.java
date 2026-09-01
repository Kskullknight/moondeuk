package kr.moondeuk.api.billing.infrastructure.persistence;

import kr.moondeuk.api.billing.domain.MemberSubscription;
import kr.moondeuk.api.billing.domain.repository.GenerationUsageRepository;
import kr.moondeuk.api.billing.domain.repository.MemberSubscriptionRepository;
import kr.moondeuk.api.billing.domain.repository.RevenueCatEventRepository;
import kr.moondeuk.api.support.AbstractPersistenceTest;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

class BillingPersistenceTest extends AbstractPersistenceTest {

    @Autowired
    GenerationUsageRepository usageRepository;

    @Autowired
    MemberSubscriptionRepository subscriptionRepository;

    @Autowired
    RevenueCatEventRepository eventRepository;

    @Test
    @DisplayName("생성 사용량 upsert — 같은 회원·결제 기간에 두 번 적립하면 합산된다")
    void addFileCount_accumulates() {
        usageRepository.addFileCount("member-1", "1790000000000", 3);
        usageRepository.addFileCount("member-1", "1790000000000", 2);

        assertThat(usageRepository.findFileCount("member-1", "1790000000000")).isEqualTo(5);
    }

    @Test
    @DisplayName("생성 사용량 — 다른 결제 기간은 0부터 시작한다")
    void addFileCount_isolatedByPeriod() {
        usageRepository.addFileCount("member-1", "1790000000000", 3);

        assertThat(usageRepository.findFileCount("member-1", "1792600000000")).isZero();
    }

    @Test
    @DisplayName("예약 — 한도 이내면 원자적으로 증가하고 true, 초과면 그대로 두고 false")
    void tryReserve_withinLimitThenRejectsOverflow() {
        assertThat(usageRepository.tryReserve("m", "p", 8, 10)).isTrue();  // 0 -> 8
        assertThat(usageRepository.tryReserve("m", "p", 2, 10)).isTrue();  // 8 -> 10
        assertThat(usageRepository.tryReserve("m", "p", 1, 10)).isFalse(); // 10+1 > 10 거부
        assertThat(usageRepository.findFileCount("m", "p")).isEqualTo(10);
    }

    @Test
    @DisplayName("예약 해제 — 예약분을 되돌리고, 0 미만으로는 내려가지 않는다")
    void releaseFileCount_floorsAtZero() {
        usageRepository.tryReserve("m", "p", 3, 10);
        usageRepository.releaseFileCount("m", "p", 5); // 3 - 5 → 0으로 바닥
        assertThat(usageRepository.findFileCount("m", "p")).isZero();
    }

    @Test
    @DisplayName("웹훅 이벤트 멱등 게이트 — 첫 처리만 true")
    void markProcessed_onlyOnce() {
        assertThat(eventRepository.markProcessed("evt-1")).isTrue();
        assertThat(eventRepository.markProcessed("evt-1")).isFalse();
    }

    @Test
    @DisplayName("구독 저장·조회 — 만료 시각 기준 활성 판정")
    void subscription_roundTrip() {
        Instant expiresAt = Instant.now().plusSeconds(3600);
        subscriptionRepository.save(
                MemberSubscription.of("member-1", "premium", "PLAY_STORE", "SANDBOX", expiresAt));

        MemberSubscription found = subscriptionRepository.findById("member-1").orElseThrow();
        assertThat(found.isActiveAt(Instant.now())).isTrue();
        assertThat(found.isActiveAt(expiresAt.plusSeconds(1))).isFalse();
    }
}
