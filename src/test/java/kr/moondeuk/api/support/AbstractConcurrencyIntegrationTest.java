package kr.moondeuk.api.support;

import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * 동시성 통합 테스트 공용 베이스(DEV-536).
 *
 * <p>공용 컨텍스트는 커넥션 풀을 2로 제한하는데, 동시 트랜잭션 2개가 열린 상태에서
 * REQUIRES_NEW 내부 트랜잭션이 커넥션 1개를 더 요구하는 순간 풀 고갈로 교착한다.
 * 풀만 늘린 별도 컨텍스트를 쓴다 — 캐시 키 분리(이 클래스의 @DynamicPropertySource
 * 존재 자체가 키를 가른다)는 의도적.
 */
public abstract class AbstractConcurrencyIntegrationTest extends AbstractApiIntegrationTest {

    @DynamicPropertySource
    static void concurrencyProperties(DynamicPropertyRegistry registry) {
        // 같은 키 재등록은 부모 등록이 마지막에 실행돼 덮어쓴다 — 부모가 열어둔 필드로 올린다.
        maxPoolSize = 6;
    }

    /** 이 뒤에 새로 뜨는 다른 컨텍스트가 6을 물려받지 않도록 되돌린다(캐시된 컨텍스트는 영향 없음). */
    @org.junit.jupiter.api.AfterAll
    static void restorePoolSize() {
        maxPoolSize = 2;
    }

    /** 스레드들을 barrier로 동시 출발시키고, 각 스레드가 던진 예외를 모아 돌려준다. */
    protected static List<Throwable> runConcurrently(int threads, Runnable task)
            throws InterruptedException {
        CyclicBarrier barrier = new CyclicBarrier(threads);
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        List<Throwable> failures = Collections.synchronizedList(new ArrayList<>());
        try {
            for (int i = 0; i < threads; i++) {
                pool.execute(() -> {
                    try {
                        barrier.await();
                        task.run();
                    } catch (Throwable t) {
                        failures.add(t);
                    }
                });
            }
        } finally {
            pool.shutdown();
            if (!pool.awaitTermination(60, TimeUnit.SECONDS)) {
                pool.shutdownNow();
            }
        }
        return failures;
    }
}
