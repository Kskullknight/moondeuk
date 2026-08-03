package kr.moondeuk.api.shared.logging;

import kr.moondeuk.api.shared.config.AsyncConfig;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.core.task.TaskDecorator;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

class AsyncMdcPropagationTest {

    @AfterEach
    void clearTestThreadMdc() {
        MDC.clear();
    }

    @Test
    void MDC값이_실제_스레드_경계를_넘어_전파되고_완료_후_풀_스레드에서_지워진다() throws Exception {
        TaskDecorator decorator = new AsyncConfig().mdcTaskDecorator();

        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(1);
        executor.setMaxPoolSize(1);
        executor.setTaskDecorator(decorator);
        executor.afterPropertiesSet();

        try {
            MDC.put("traceId", "unit-test-42");

            // Task 1: 비동기 스레드에서 MDC 값 캡처
            AtomicReference<String> capturedValue = new AtomicReference<>();
            CountDownLatch latch1 = new CountDownLatch(1);
            Future<?> task1 = executor.submit(() -> {
                capturedValue.set(MDC.get("traceId"));
                latch1.countDown();
            });
            assertThat(latch1.await(3, TimeUnit.SECONDS)).isTrue();
            task1.get(3, TimeUnit.SECONDS);

            // Task 1 완료 후: 테스트 스레드 MDC는 그대로
            assertThat(MDC.get("traceId"))
                    .as("테스트 스레드 MDC는 비동기 태스크 실행 후에도 변하지 않아야 한다")
                    .isEqualTo("unit-test-42");

            // MDC 값이 풀 스레드에서 보였어야 함
            assertThat(capturedValue.get())
                    .as("MDC 값이 비동기 스레드에서도 읽혀야 한다")
                    .isEqualTo("unit-test-42");

            // 테스트 스레드 MDC를 지운 뒤 Task 2 제출 — decorator가 빈 컨텍스트를 복사하므로
            // 풀 스레드에 잔류 MDC가 없어야 함을 검증
            MDC.clear();

            AtomicReference<String> afterClear = new AtomicReference<>("not-null-sentinel");
            CountDownLatch latch2 = new CountDownLatch(1);
            Future<?> task2 = executor.submit(() -> {
                afterClear.set(MDC.get("traceId"));
                latch2.countDown();
            });
            assertThat(latch2.await(3, TimeUnit.SECONDS)).isTrue();
            task2.get(3, TimeUnit.SECONDS);

            assertThat(afterClear.get())
                    .as("이전 태스크 완료 후 풀 스레드의 MDC는 null이어야 한다")
                    .isNull();

        } finally {
            executor.shutdown();
        }
    }
}
