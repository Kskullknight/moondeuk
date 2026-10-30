package kr.moondeuk.api.shared.diagnostics;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.TaskScheduler;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.ScheduledFuture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * live set 증가량 트리거 — 히스토그램이 1시간마다 Full GC 직후 재는 Old Gen 을 입력으로,
 * "기준점 + step 이상"이 두 번 연속일 때만 덤프하고 기준점을 그 값으로 옮긴다.
 * 한 번만 넘은 측정(잡 진행 중 피크)은 후보로만 두었다가 다음 측정이 기준 아래면 버린다.
 */
class HeapDumpTriggerTest {

    static final long STEP_MB = 50;
    static final int MAX_DUMPS = 6;

    HeapDumpUploader uploader;
    TaskScheduler taskScheduler;
    ListAppender<ILoggingEvent> logs;
    Logger logger;

    @BeforeEach
    void setUp() {
        uploader = mock(HeapDumpUploader.class);
        taskScheduler = mock(TaskScheduler.class);
        when(uploader.dumpAndUpload(anyString()))
                .thenReturn(new HeapDumpUploader.Result("diagnostics/heap-dumps/heap-x.hprof.gz", 100, 10, 5));
        logger = (Logger) LoggerFactory.getLogger(HeapDumpTrigger.class);
        logs = new ListAppender<>();
        logs.start();
        logger.addAppender(logs);
    }

    @AfterEach
    void tearDown() {
        logger.detachAppender(logs);
    }

    HeapDumpTrigger trigger(Duration startupDelay) {
        return new HeapDumpTrigger(uploader, taskScheduler, STEP_MB, MAX_DUMPS, startupDelay);
    }

    @Nested
    class live_set_증가량_트리거 {

        @Test
        void 첫_측정은_기준점이_되고_덤프하지_않는다() {
            // given
            HeapDumpTrigger trigger = trigger(null);

            // when
            trigger.onOldGenAfterGc(68);

            // then
            verifyNoInteractions(uploader);
            assertThat(trigger.baselineMb()).isEqualTo(68);
        }

        @Test
        void 기준점_더하기_step_미만이면_아무것도_하지_않는다() {
            // given
            HeapDumpTrigger trigger = trigger(null);
            trigger.onOldGenAfterGc(68);

            // when
            trigger.onOldGenAfterGc(117);   // 경계값: 기준점 + step - 1
            trigger.onOldGenAfterGc(100);

            // then
            verifyNoInteractions(uploader);
            assertThat(trigger.baselineMb()).isEqualTo(68);
        }

        @Test
        void 기준점_더하기_step_이상이_두_번_연속이면_두_번째에_덤프하고_기준점을_그_값으로_옮긴다() {
            // given
            HeapDumpTrigger trigger = trigger(null);
            trigger.onOldGenAfterGc(68);

            // when
            trigger.onOldGenAfterGc(118);   // 경계값: == 기준점 + step → 후보, 아직 안 찍는다
            verifyNoInteractions(uploader);
            trigger.onOldGenAfterGc(121);   // 연속 확인 → 덤프

            // then
            verify(uploader).dumpAndUpload("live-set-121mb");
            verify(uploader, times(1)).dumpAndUpload(anyString());
            assertThat(trigger.baselineMb()).isEqualTo(121);
        }

        @Test
        void 한_번_넘은_뒤_다음_측정이_기준_아래로_돌아오면_후보를_버리고_덤프하지_않는다() {
            // given — 잡 진행 중 피크가 정각 측정에 한 번 걸린 경우
            HeapDumpTrigger trigger = trigger(null);
            trigger.onOldGenAfterGc(68);

            // when
            trigger.onOldGenAfterGc(450);   // 피크 → 후보
            trigger.onOldGenAfterGc(85);    // 잡 끝남 → 후보 취소
            trigger.onOldGenAfterGc(130);   // 다시 한 번 넘음 → 새 후보(이전 후보는 이어지지 않는다)

            // then
            verifyNoInteractions(uploader);
            assertThat(trigger.baselineMb()).isEqualTo(68);
            assertThat(trigger.candidate()).isTrue();
        }

        @Test
        void 덤프_뒤에는_새_기준점_더하기_step_부터_다시_센다() {
            // given
            HeapDumpTrigger trigger = trigger(null);
            trigger.onOldGenAfterGc(68);
            trigger.onOldGenAfterGc(120);
            trigger.onOldGenAfterGc(121);   // 덤프 1, 기준점 121

            // when
            trigger.onOldGenAfterGc(170);   // 경계값: 171 미만 → 아무것도 아님
            trigger.onOldGenAfterGc(171);   // == 121 + 50 → 후보
            trigger.onOldGenAfterGc(175);   // 연속 확인 → 덤프 2

            // then
            InOrder inOrder = inOrder(uploader);
            inOrder.verify(uploader).dumpAndUpload("live-set-121mb");
            inOrder.verify(uploader).dumpAndUpload("live-set-175mb");
            verify(uploader, times(2)).dumpAndUpload(anyString());
            assertThat(trigger.baselineMb()).isEqualTo(175);
        }

        @Test
        void 상한_횟수에_닿으면_더_올라가도_덤프하지_않는다() {
            // given
            HeapDumpTrigger trigger = new HeapDumpTrigger(uploader, taskScheduler, STEP_MB, 1, null);
            trigger.onOldGenAfterGc(68);
            trigger.onOldGenAfterGc(120);
            trigger.onOldGenAfterGc(121);   // 덤프 1 = 상한

            // when
            trigger.onOldGenAfterGc(200);
            trigger.onOldGenAfterGc(210);

            // then
            verify(uploader, times(1)).dumpAndUpload(anyString());
        }

        @Test
        void 상한이_0이면_기준점만_잡고_덤프하지_않는다() {
            // given
            HeapDumpTrigger trigger = new HeapDumpTrigger(uploader, taskScheduler, STEP_MB, 0, null);

            // when
            trigger.onOldGenAfterGc(68);
            trigger.onOldGenAfterGc(200);
            trigger.onOldGenAfterGc(210);

            // then
            verifyNoInteractions(uploader);
        }

        @Test
        void Old_Gen_을_못_읽은_음수는_기준점과_후보_상태를_건드리지_않는다() {
            // given
            HeapDumpTrigger trigger = trigger(null);

            // when
            trigger.onOldGenAfterGc(-1);    // 기준점이 잡히기 전
            assertThat(trigger.baselineMb()).isNull();
            trigger.onOldGenAfterGc(68);
            trigger.onOldGenAfterGc(120);   // 후보
            trigger.onOldGenAfterGc(-1);    // 후보 유지
            trigger.onOldGenAfterGc(122);   // 연속 확인 → 덤프

            // then
            verify(uploader).dumpAndUpload("live-set-122mb");
        }

        @Test
        void 덤프가_실패해도_예외를_삼키고_기준점은_옮겨_같은_단계를_재시도하지_않는다() {
            // given
            when(uploader.dumpAndUpload("live-set-121mb"))
                    .thenThrow(new HeapDumpUploader.HeapDumpException("힙 덤프 업로드에 실패했습니다. key=k", new RuntimeException("AccessDenied")));
            HeapDumpTrigger trigger = trigger(null);
            trigger.onOldGenAfterGc(68);
            trigger.onOldGenAfterGc(120);

            // when & then
            assertThatCode(() -> trigger.onOldGenAfterGc(121)).doesNotThrowAnyException();
            assertThat(trigger.baselineMb()).isEqualTo(121);
            trigger.onOldGenAfterGc(125);                                   // 121 + 50 미만 → 재시도 없음
            verify(uploader, times(1)).dumpAndUpload(anyString());
            List<ILoggingEvent> errors = logs.list.stream().filter(e -> e.getLevel() == Level.ERROR).toList();
            assertThat(errors).hasSize(1);
            assertThat(errors.getFirst().getFormattedMessage()).startsWith("힙 덤프 실패 [reason=live-set-121mb");
            assertThat(errors.getFirst().getThrowableProxy()).isNotNull();
        }

        @Test
        void step_은_1MB_이상_상한은_0_이상이어야_한다() {
            // when & then
            assertThatThrownBy(() -> new HeapDumpTrigger(uploader, taskScheduler, 0, MAX_DUMPS, null))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("live-set-step-mb");
            assertThatThrownBy(() -> new HeapDumpTrigger(uploader, taskScheduler, STEP_MB, -1, null))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("live-set-max-dumps");
        }
    }

    @Nested
    class 기동_후_지연_트리거 {

        @Test
        void 지연이_설정되면_그_시각에_startup_사유_덤프를_예약한다() {
            // given
            Duration delay = Duration.ofMinutes(30);
            Instant before = Instant.now();
            HeapDumpTrigger trigger = trigger(delay);

            // when
            trigger.scheduleStartupDump();

            // then
            ArgumentCaptor<Runnable> task = ArgumentCaptor.forClass(Runnable.class);
            ArgumentCaptor<Instant> at = ArgumentCaptor.forClass(Instant.class);
            verify(taskScheduler).schedule(task.capture(), at.capture());
            assertThat(at.getValue()).isBetween(before.plus(delay), Instant.now().plus(delay));
            verifyNoInteractions(uploader);                 // 예약만, 아직 덤프 아님

            task.getValue().run();
            verify(uploader).dumpAndUpload("startup");
        }

        @Test
        void 지연이_없으면_예약하지_않는다() {
            // given
            HeapDumpTrigger trigger = trigger(null);

            // when
            trigger.scheduleStartupDump();

            // then
            verify(taskScheduler, never()).schedule(any(Runnable.class), any(Instant.class));
        }

        @Test
        void 기동_덤프는_live_set_횟수_상한에_포함되지_않는다() {
            // given
            HeapDumpTrigger trigger = new HeapDumpTrigger(uploader, taskScheduler, STEP_MB, 1, Duration.ofMinutes(1));
            trigger.scheduleStartupDump();
            ArgumentCaptor<Runnable> task = ArgumentCaptor.forClass(Runnable.class);
            verify(taskScheduler).schedule(task.capture(), any(Instant.class));

            // when
            task.getValue().run();                           // 기동 덤프 1회
            trigger.onOldGenAfterGc(68);
            trigger.onOldGenAfterGc(120);
            trigger.onOldGenAfterGc(121);                    // live set 덤프 1회(상한 1)

            // then
            verify(uploader).dumpAndUpload("startup");
            verify(uploader).dumpAndUpload("live-set-121mb");
        }
    }

    @Nested
    class 고정_주기_트리거 {

        ScheduledFuture<?> future;

        @BeforeEach
        void stubSchedule() {
            future = mock(ScheduledFuture.class);
            org.mockito.Mockito.<ScheduledFuture<?>>when(
                    taskScheduler.scheduleWithFixedDelay(any(Runnable.class), any(Instant.class), any(Duration.class)))
                    .thenReturn(future);
        }

        HeapDumpTrigger fixed(Duration interval, int maxDumps) {
            return new HeapDumpTrigger(uploader, taskScheduler, STEP_MB, MAX_DUMPS, null, interval, maxDumps);
        }

        Runnable scheduledTask() {
            ArgumentCaptor<Runnable> task = ArgumentCaptor.forClass(Runnable.class);
            verify(taskScheduler).scheduleWithFixedDelay(task.capture(), any(Instant.class), any(Duration.class));
            return task.getValue();
        }

        @Test
        void 주기가_설정되면_한_주기_뒤부터_고정_지연으로_반복_덤프를_예약한다() {
            // given
            Duration interval = Duration.ofMinutes(1);
            Instant before = Instant.now();
            HeapDumpTrigger trigger = fixed(interval, 100);

            // when
            trigger.scheduleFixedIntervalDumps();

            // then
            ArgumentCaptor<Instant> at = ArgumentCaptor.forClass(Instant.class);
            verify(taskScheduler).scheduleWithFixedDelay(any(Runnable.class), at.capture(), eq(interval));
            assertThat(at.getValue()).isBetween(before.plus(interval), Instant.now().plus(interval));
            verifyNoInteractions(uploader);                 // 예약만, 아직 덤프 아님

            scheduledTask().run();
            verify(uploader).dumpAndUpload("fixed-1");
        }

        @Test
        void 상한_횟수만큼_덤프하면_예약을_취소하고_더_덤프하지_않는다() {
            // given
            HeapDumpTrigger trigger = fixed(Duration.ofMinutes(1), 2);
            trigger.scheduleFixedIntervalDumps();
            Runnable task = scheduledTask();

            // when
            task.run();
            task.run();
            task.run();

            // then
            InOrder order = inOrder(uploader, future);
            order.verify(uploader).dumpAndUpload("fixed-1");
            order.verify(uploader).dumpAndUpload("fixed-2");
            order.verify(future).cancel(false);
            verify(uploader, times(2)).dumpAndUpload(anyString());
        }

        @Test
        void 덤프가_실패해도_예외를_삼키고_횟수를_센_뒤_다음_주기에_계속한다() {
            // given
            when(uploader.dumpAndUpload("fixed-1")).thenThrow(new HeapDumpUploader.HeapDumpException("업로드 실패", null));
            HeapDumpTrigger trigger = fixed(Duration.ofMinutes(1), 100);
            trigger.scheduleFixedIntervalDumps();
            Runnable task = scheduledTask();

            // when
            assertThatCode(task::run).doesNotThrowAnyException();
            task.run();

            // then
            verify(uploader).dumpAndUpload("fixed-2");
        }

        @Test
        void 주기가_없거나_상한이_0이면_예약하지_않는다() {
            // given
            HeapDumpTrigger noInterval = fixed(null, 100);
            HeapDumpTrigger zeroMax = fixed(Duration.ofMinutes(1), 0);

            // when
            noInterval.scheduleFixedIntervalDumps();
            zeroMax.scheduleFixedIntervalDumps();

            // then
            verify(taskScheduler, never()).scheduleWithFixedDelay(any(Runnable.class), any(Instant.class), any(Duration.class));
        }

        @Test
        void 주기는_양수_상한은_0_이상이어야_한다() {
            // when & then
            assertThatThrownBy(() -> fixed(Duration.ZERO, 100)).isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> fixed(Duration.ofMinutes(1), -1)).isInstanceOf(IllegalArgumentException.class);
        }
    }
}
