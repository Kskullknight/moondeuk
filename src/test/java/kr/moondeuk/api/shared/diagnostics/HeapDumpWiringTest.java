package kr.moondeuk.api.shared.diagnostics;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.boot.convert.ApplicationConversionService;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.scheduling.TaskScheduler;
import software.amazon.awssdk.services.s3.S3Client;

import java.time.Duration;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/**
 * 스프링 배선 검증 — 프로퍼티 → 빈 조건·Duration 변환·리스너 주입이 실제 컨텍스트에서 맞물리는지.
 * Boot 와 같은 변환기(ApplicationConversionService)를 달아 빈 문자열 → null, "PT30M" → Duration 을 그대로 재현한다.
 */
class HeapDumpWiringTest {

    final TaskScheduler taskScheduler = mock(TaskScheduler.class);

    final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withInitializer(ctx -> ctx.getBeanFactory().setConversionService(ApplicationConversionService.getSharedInstance()))
            .withBean(S3Client.class, () -> mock(S3Client.class))
            .withBean(TaskScheduler.class, () -> taskScheduler)
            .withUserConfiguration(HeapHistogramScheduler.class, HeapDumpUploader.class, HeapDumpTrigger.class)
            .withPropertyValues(
                    "app.s3.bucket=moondeuk-test",
                    "app.diagnostics.heap-histogram.enabled=true",
                    "app.diagnostics.heap-histogram.top-lines=40",
                    "app.diagnostics.heap-dump.live-set-step-mb=50",
                    "app.diagnostics.heap-dump.live-set-max-dumps=6",
                    "app.diagnostics.heap-dump.fixed-max-dumps=100",
                    "app.diagnostics.heap-dump.s3-key-prefix=diagnostics/heap-dumps",
                    "app.diagnostics.heap-dump.work-dir=/tmp/heap-dumps-test");

    @Nested
    class 기본값 {

        @Test
        void heap_dump_enabled_가_없으면_덤프_빈은_뜨지_않고_히스토그램만_뜬다() {
            runner.withPropertyValues("app.diagnostics.heap-dump.startup-delay=")
                    .run(ctx -> {
                        assertThat(ctx).hasSingleBean(HeapHistogramScheduler.class);
                        assertThat(ctx).doesNotHaveBean(HeapDumpUploader.class);
                        assertThat(ctx).doesNotHaveBean(HeapDumpTrigger.class);
                    });
        }
    }

    @Nested
    class 켠_경우 {

        @Test
        void startup_delay_가_빈_문자열이면_기동_덤프를_예약하지_않는다() {
            runner.withPropertyValues("app.diagnostics.heap-dump.enabled=true", "app.diagnostics.heap-dump.startup-delay=")
                    .run(ctx -> {
                        assertThat(ctx).hasSingleBean(HeapDumpUploader.class);
                        assertThat(ctx).hasSingleBean(HeapDumpTrigger.class);
                        verify(taskScheduler, never()).schedule(any(Runnable.class), any(Instant.class));
                    });
        }

        @Test
        void startup_delay_가_ISO_기간이면_그만큼_뒤에_기동_덤프를_예약한다() {
            Instant before = Instant.now();
            runner.withPropertyValues("app.diagnostics.heap-dump.enabled=true", "app.diagnostics.heap-dump.startup-delay=PT30M")
                    .run(ctx -> {
                        assertThat(ctx).hasSingleBean(HeapDumpTrigger.class);
                        verify(taskScheduler).schedule(any(Runnable.class),
                                org.mockito.ArgumentMatchers.argThat((Instant at) ->
                                        !at.isBefore(before.plus(Duration.ofMinutes(30)))
                                                && !at.isAfter(Instant.now().plus(Duration.ofMinutes(30)))));
                    });
        }

        @Test
        void live_set_step_과_상한_횟수가_프로퍼티에서_주입된다() {
            runner.withPropertyValues("app.diagnostics.heap-dump.enabled=true", "app.diagnostics.heap-dump.startup-delay=")
                    .run(ctx -> {
                        HeapDumpTrigger trigger = ctx.getBean(HeapDumpTrigger.class);
                        assertThat(trigger.liveSetStepMb()).isEqualTo(50L);
                        assertThat(trigger.liveSetMaxDumps()).isEqualTo(6);
                        assertThat(trigger.baselineMb()).isNull();          // 첫 히스토그램 전엔 기준점 없음
                    });
        }

        @Test
        void 트리거가_히스토그램_스케줄러의_리스너로_주입된다() {
            runner.withPropertyValues("app.diagnostics.heap-dump.enabled=true", "app.diagnostics.heap-dump.startup-delay=")
                    .run(ctx -> {
                        HeapHistogramScheduler scheduler = ctx.getBean(HeapHistogramScheduler.class);
                        assertThat(scheduler).extracting("listeners").asInstanceOf(org.assertj.core.api.InstanceOfAssertFactories.LIST)
                                .singleElement().isInstanceOf(HeapDumpTrigger.class);
                    });
        }

        @Test
        void fixed_interval_이_없으면_고정_주기_덤프를_예약하지_않는다() {
            runner.withPropertyValues("app.diagnostics.heap-dump.enabled=true", "app.diagnostics.heap-dump.startup-delay=",
                            "app.diagnostics.heap-dump.fixed-interval=")
                    .run(ctx -> {
                        assertThat(ctx).hasSingleBean(HeapDumpTrigger.class);
                        verify(taskScheduler, never()).scheduleWithFixedDelay(any(Runnable.class), any(Instant.class), any(Duration.class));
                    });
        }

        @Test
        void fixed_interval_이_ISO_기간이면_그_주기로_고정_주기_덤프를_예약한다() {
            runner.withPropertyValues("app.diagnostics.heap-dump.enabled=true", "app.diagnostics.heap-dump.startup-delay=",
                            "app.diagnostics.heap-dump.fixed-interval=PT1M")
                    .run(ctx -> {
                        assertThat(ctx).hasSingleBean(HeapDumpTrigger.class);
                        verify(taskScheduler).scheduleWithFixedDelay(any(Runnable.class), any(Instant.class),
                                org.mockito.ArgumentMatchers.eq(Duration.ofMinutes(1)));
                    });
        }
    }
}
