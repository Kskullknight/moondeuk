package kr.moondeuk.api.review.report;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * DEV-634 §F-2(동시): 같은 리포트에 동시에 재생성을 요청해도 202 는 하나, 나머지는 409, 잡은 하나만 생긴다.
 *
 * <p>선점은 {@code quiz_folder.regeneration_job_id} 조건부 UPDATE — 폴더 단위라 더블탭이 한 행으로 막힌다.
 * 공용 컨텍스트의 커넥션 풀은 2 라 스레드 2개로 겨룬다(FolderReportConcurrencyTest 와 같은 이유).
 */
class WeakRegenerationConcurrencyTest extends WeakRegenerationApiTestSupport {

    @Test
    void 같은_리포트에_동시에_재생성을_요청해도_202는_하나이고_잡은_하나만_생긴다() throws Exception {
        Seed seed = seedRegenerableCycle("sub-regen-concurrent");
        int threads = 2;

        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        List<Integer> statuses = Collections.synchronizedList(new ArrayList<>());
        List<Throwable> failures = Collections.synchronizedList(new ArrayList<>());
        try {
            for (int i = 0; i < threads; i++) {
                pool.execute(() -> {
                    ready.countDown();
                    try {
                        start.await();
                        statuses.add(regenerate(seed.token(), seed.reportId())
                                .andReturn().getResponse().getStatus());
                    } catch (Throwable t) {
                        failures.add(t);
                    }
                });
            }
            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            start.countDown();
        } finally {
            pool.shutdown();
            assertThat(pool.awaitTermination(60, TimeUnit.SECONDS)).isTrue();
        }

        assertThat(failures).isEmpty();
        assertThat(statuses).hasSize(threads);
        assertThat(statuses.stream().filter(status -> status == 202).count()).isEqualTo(1);
        assertThat(statuses.stream().filter(status -> status == 409).count()).isEqualTo(threads - 1);
        assertThat(regenerationJobs(seed.folderId())).hasSize(1);
        // 교체도 한 번만 — 옛 퀴즈 4개가 지워지고 새 세트 하나만 남는다
        assertThat(activeConceptQuizIds(seed.folderId())).isNotEmpty().hasSizeLessThanOrEqualTo(4);
    }
}
