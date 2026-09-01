package kr.moondeuk.api.billing.infrastructure.persistence;

import kr.moondeuk.api.billing.domain.repository.GenerationUsageRepository;
import kr.moondeuk.api.support.AbstractApiIntegrationTest;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;

// 쿼터 예약 원자성 — 검사-후-증가 race(리뷰 F2)를 실제 MySQL에서 검증한다.
// @DataJpaTest는 테스트 스레드가 롤백 tx로 커넥션 1개를 물어 워커가 직렬화되므로,
// 커넥션을 물지 않는 @SpringBootTest 베이스(AbstractApiIntegrationTest)로 실제 동시 실행을 만든다.
class QuotaReservationConcurrencyTest extends AbstractApiIntegrationTest {

    @Autowired
    GenerationUsageRepository usageRepository;

    @Test
    @DisplayName("한도 1에서 동시 예약 2건 — 정확히 하나만 성공한다")
    void tryReserve_concurrent_onlyOneSucceeds() throws Exception {
        String member = UUID.randomUUID().toString(); // member_id VARCHAR(36) — UUID 36자에 딱 맞춤
        String periodKey = "1790000000000";

        CountDownLatch latch = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Callable<Boolean> reserve = () -> {
                latch.await();
                return usageRepository.tryReserve(member, periodKey, 1, 1);
            };
            Future<Boolean> f1 = pool.submit(reserve);
            Future<Boolean> f2 = pool.submit(reserve);
            latch.countDown();

            boolean r1 = f1.get();
            boolean r2 = f2.get();

            // 한도 1 — 정확히 하나만 예약에 성공, 사용량도 1을 넘지 않아야 한다
            assertThat(r1 ^ r2).as("동시 예약 2건 중 정확히 하나만 성공").isTrue();
            assertThat(usageRepository.findFileCount(member, periodKey)).isEqualTo(1);
        } finally {
            pool.shutdownNow();
        }
    }
}
