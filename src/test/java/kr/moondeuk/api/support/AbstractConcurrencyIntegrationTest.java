package kr.moondeuk.api.support;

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
 * <p>공용 컨텍스트의 커넥션 풀 2 를 그대로 쓴다. 예전엔 채점 트랜잭션 안의 push_schedule
 * REQUIRES_NEW 가 커넥션을 하나 더 요구해 풀 2 에서 교착했기 때문에 6 으로 올려 우회했지만,
 * DEV-609 에서 그 중첩을 없앴다 — 요청 하나가 커넥션을 겹쳐 쥐지 않으므로 풀 2 로 충분하고,
 * 오히려 작은 풀이 교착 회귀를 바로 드러낸다.
 */
public abstract class AbstractConcurrencyIntegrationTest extends AbstractApiIntegrationTest {

    /** 예외를 던질 수 있는 작업 — MockMvc.perform 처럼 checked exception 을 던지는 호출을 그대로 감싼다. */
    @FunctionalInterface
    protected interface ConcurrentTask<T> {
        void run(T input) throws Exception;
    }

    /** 스레드들을 barrier로 동시 출발시키고, 각 스레드가 던진 예외를 모아 돌려준다. */
    protected static List<Throwable> runConcurrently(int threads, Runnable task)
            throws InterruptedException {
        return runConcurrently(Collections.nCopies(threads, (Void) null), ignored -> task.run());
    }

    /** 입력마다 스레드 하나씩, barrier로 동시 출발시키고 각 스레드가 던진 예외를 모아 돌려준다. */
    protected static <T> List<Throwable> runConcurrently(List<T> inputs, ConcurrentTask<T> task)
            throws InterruptedException {
        CyclicBarrier barrier = new CyclicBarrier(inputs.size());
        ExecutorService pool = Executors.newFixedThreadPool(inputs.size());
        List<Throwable> failures = Collections.synchronizedList(new ArrayList<>());
        try {
            for (T input : inputs) {
                pool.execute(() -> {
                    try {
                        barrier.await();
                        task.run(input);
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
