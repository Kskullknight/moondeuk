package kr.moondeuk.api.shared.config;

import io.opentelemetry.context.Context;
import io.opentelemetry.context.ContextKey;
import io.opentelemetry.context.Scope;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.core.task.TaskDecorator;

import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

class AsyncConfigTest {

    private static final ContextKey<String> KEY = ContextKey.named("test-key");

    private final TaskDecorator decorator = new AsyncConfig().mdcTaskDecorator();

    // 데코레이트는 제출 스레드에서, 실행은 다른 스레드에서 — 실행기의 실제 동작과 같다
    private static void runOnOtherThread(Runnable runnable) throws InterruptedException {
        Thread thread = Thread.ofVirtual().start(runnable);
        thread.join();
    }

    @Nested
    class OTel_컨텍스트_전파 {

        @Test
        void 제출_시점의_OTel_컨텍스트가_실행_스레드에서_현재_컨텍스트가_된다() throws InterruptedException {
            // given
            AtomicReference<String> seen = new AtomicReference<>();
            Runnable decorated;
            try (Scope ignored = Context.current().with(KEY, "file-span").makeCurrent()) {
                decorated = decorator.decorate(() -> seen.set(Context.current().get(KEY)));
            }

            // when
            runOnOtherThread(decorated);

            // then
            assertThat(seen.get()).isEqualTo("file-span");
        }

        @Test
        void 실행이_끝나면_실행_스레드의_OTel_컨텍스트를_되돌린다() throws InterruptedException {
            // given
            AtomicReference<String> after = new AtomicReference<>("not-run");
            Runnable decorated;
            try (Scope ignored = Context.current().with(KEY, "file-span").makeCurrent()) {
                decorated = decorator.decorate(() -> { });
            }

            // when
            runOnOtherThread(() -> {
                decorated.run();
                after.set(Context.current().get(KEY));
            });

            // then
            assertThat(after.get()).isNull();
        }
    }

    @Nested
    class MDC_전파 {

        @Test
        void 제출_시점의_MDC가_실행_스레드에_전파된다() throws InterruptedException {
            // given
            AtomicReference<String> seen = new AtomicReference<>();
            MDC.put("jobId", "job-1");
            Runnable decorated;
            try {
                decorated = decorator.decorate(() -> seen.set(MDC.get("jobId")));
            } finally {
                MDC.remove("jobId");
            }

            // when
            runOnOtherThread(decorated);

            // then
            assertThat(seen.get()).isEqualTo("job-1");
        }
    }
}
