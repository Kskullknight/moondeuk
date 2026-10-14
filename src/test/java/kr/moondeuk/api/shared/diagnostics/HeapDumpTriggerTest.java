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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class HeapDumpTriggerTest {

    static final List<Long> THRESHOLDS_MB = List.of(300L, 500L);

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
        return new HeapDumpTrigger(uploader, taskScheduler, THRESHOLDS_MB, startupDelay);
    }

    @Nested
    class 계단식_임계치_트리거 {

        @Test
        void 첫_임계치_미만이면_덤프하지_않는다() {
            // given
            HeapDumpTrigger trigger = trigger(null);

            // when
            trigger.onOldGenAfterGc(299);

            // then
            verifyNoInteractions(uploader);
        }

        @Test
        void 임계치를_하나씩_넘을_때마다_그_임계치_사유로_한_번씩_덤프한다() {
            // given
            HeapDumpTrigger trigger = trigger(null);

            // when
            trigger.onOldGenAfterGc(300);   // 경계값: == 첫 임계치
            trigger.onOldGenAfterGc(350);   // 같은 구간 — 다시 찍지 않는다
            trigger.onOldGenAfterGc(499);
            trigger.onOldGenAfterGc(500);   // 경계값: == 둘째 임계치
            trigger.onOldGenAfterGc(700);   // 임계치 소진 — 더 올라가도 끝

            // then
            InOrder inOrder = inOrder(uploader);
            inOrder.verify(uploader).dumpAndUpload("old-gen-300mb");
            inOrder.verify(uploader).dumpAndUpload("old-gen-500mb");
            verify(uploader, times(2)).dumpAndUpload(anyString());
        }

        @Test
        void 한_번에_두_단계를_넘으면_한_번만_찍고_둘_다_소진한다() {
            // given
            HeapDumpTrigger trigger = trigger(null);

            // when
            trigger.onOldGenAfterGc(620);   // 300·500 동시 통과
            trigger.onOldGenAfterGc(640);

            // then
            verify(uploader, times(1)).dumpAndUpload("old-gen-500mb");   // 가장 높은 임계치 이름으로
            verify(uploader, times(1)).dumpAndUpload(anyString());
        }

        @Test
        void Old_Gen_을_못_읽은_음수는_무시한다() {
            // given
            HeapDumpTrigger trigger = trigger(null);

            // when
            trigger.onOldGenAfterGc(-1);

            // then
            verifyNoInteractions(uploader);
        }

        @Test
        void 한_단계가_실패해도_예외를_삼키고_그_단계는_재시도하지_않으며_다음_단계는_독립이다() {
            // given
            when(uploader.dumpAndUpload("old-gen-300mb"))
                    .thenThrow(new HeapDumpUploader.HeapDumpException("힙 덤프 업로드에 실패했습니다. key=k", new RuntimeException("AccessDenied")));
            HeapDumpTrigger trigger = trigger(null);

            // when & then
            assertThatCode(() -> trigger.onOldGenAfterGc(301)).doesNotThrowAnyException();
            trigger.onOldGenAfterGc(350);                                   // 300 단계는 다시 시도하지 않는다
            trigger.onOldGenAfterGc(500);                                   // 500 단계는 그대로 찍힌다
            verify(uploader, times(1)).dumpAndUpload("old-gen-300mb");
            verify(uploader, times(1)).dumpAndUpload("old-gen-500mb");
            List<ILoggingEvent> errors = logs.list.stream().filter(e -> e.getLevel() == Level.ERROR).toList();
            assertThat(errors).hasSize(1);
            assertThat(errors.getFirst().getFormattedMessage()).startsWith("힙 덤프 실패 [reason=old-gen-300mb");
            assertThat(errors.getFirst().getThrowableProxy()).isNotNull();
        }

        @Test
        void 임계치_목록은_정렬되고_중복은_하나로_합쳐진다() {
            // given — env 에 "500,300,300" 처럼 들어와도 300 → 500 순서로 한 번씩
            HeapDumpTrigger trigger = new HeapDumpTrigger(uploader, taskScheduler, List.of(500L, 300L, 300L), null);

            // when
            trigger.onOldGenAfterGc(300);
            trigger.onOldGenAfterGc(300);
            trigger.onOldGenAfterGc(500);

            // then
            verify(uploader, times(1)).dumpAndUpload("old-gen-300mb");
            verify(uploader, times(1)).dumpAndUpload("old-gen-500mb");
        }

        @Test
        void 임계치는_비어_있을_수_없고_모두_1MB_이상이어야_한다() {
            // when & then
            assertThatThrownBy(() -> new HeapDumpTrigger(uploader, taskScheduler, List.of(), null))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("old-gen-thresholds-mb");
            assertThatThrownBy(() -> new HeapDumpTrigger(uploader, taskScheduler, List.of(300L, 0L), null))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("old-gen-thresholds-mb");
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
        void 기동_덤프와_임계치_덤프는_서로_독립이다() {
            // given
            HeapDumpTrigger trigger = trigger(Duration.ofMinutes(1));
            trigger.scheduleStartupDump();
            ArgumentCaptor<Runnable> task = ArgumentCaptor.forClass(Runnable.class);
            verify(taskScheduler).schedule(task.capture(), any(Instant.class));

            // when
            task.getValue().run();                           // 기동 덤프 1회
            trigger.onOldGenAfterGc(301);                    // 이후 임계치 덤프 1회

            // then
            verify(uploader).dumpAndUpload("startup");
            verify(uploader).dumpAndUpload("old-gen-300mb");
        }
    }
}
