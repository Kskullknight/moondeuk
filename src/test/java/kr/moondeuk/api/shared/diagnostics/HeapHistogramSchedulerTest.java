package kr.moondeuk.api.shared.diagnostics;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import javax.management.MBeanException;
import javax.management.MBeanServer;
import java.lang.management.ManagementFactory;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class HeapHistogramSchedulerTest {

    ListAppender<ILoggingEvent> logs;
    Logger logger;

    @BeforeEach
    void attachLogCapture() {
        logger = (Logger) LoggerFactory.getLogger(HeapHistogramScheduler.class);
        logs = new ListAppender<>();
        logs.start();
        logger.addAppender(logs);
    }

    @AfterEach
    void detachLogCapture() {
        logger.detachAppender(logs);
    }

    @Nested
    class 히스토그램_로깅 {

        @Test
        void 실제_MBean_으로_상위_N줄을_한_이벤트로_남긴다() {
            // given
            HeapHistogramScheduler scheduler = new HeapHistogramScheduler(ManagementFactory.getPlatformMBeanServer(), 5);

            // when
            scheduler.logHistogram();

            // then
            assertThat(logs.list).hasSize(1);
            ILoggingEvent event = logs.list.getFirst();
            assertThat(event.getLevel()).isEqualTo(Level.WARN);
            String message = event.getFormattedMessage();
            assertThat(message).startsWith("힙 히스토그램 [")
                    .contains("oldGenAfterGcMB=", "elapsedMs=")
                    .contains("class name")          // jcmd GC.class_histogram 헤더
                    .contains("java.lang.");         // 클래스 이름만 — 사용자 데이터 없음
            // 헤더 2줄 + 상위 5줄 + 힙 요약(gcHeapInfo) 몇 줄 — 히스토그램 행(" n:" 로 시작)은 정확히 5개
            long rows = message.lines().filter(line -> line.matches("\\s*\\d+:\\s+\\d+\\s+\\d+\\s+.*")).count();
            assertThat(rows).isEqualTo(5);
        }

        @Test
        void top_lines_가_출력보다_크면_전체를_남긴다() {
            String histogram = " num  #instances  #bytes  class name\n----\n   1:  10  100  [B\n   2:  5  50  java.lang.String";

            assertThat(HeapHistogramScheduler.topLines(histogram, 10)).isEqualTo(histogram);
            assertThat(HeapHistogramScheduler.topLines(histogram, 1))
                    .isEqualTo(" num  #instances  #bytes  class name\n----\n   1:  10  100  [B");
        }
    }

    @Nested
    class 리스너_연계 {

        @Test
        void 로그를_남긴_뒤_리스너에_GC_직후_Old_Gen_MB_를_전달한다() {
            // given
            List<Long> received = new ArrayList<>();
            HeapHistogramScheduler scheduler = new HeapHistogramScheduler(
                    ManagementFactory.getPlatformMBeanServer(), 5, List.of(received::add, received::add));

            // when
            scheduler.logHistogram();

            // then
            assertThat(received).hasSize(2);                       // 리스너마다 한 번씩
            assertThat(received.get(0)).isEqualTo(received.get(1));
            assertThat(received.get(0)).isGreaterThanOrEqualTo(-1L); // G1 이면 실제 MB, 아니면 -1
            assertThat(logs.list).hasSize(1);
            assertThat(logs.list.getFirst().getFormattedMessage())
                    .contains("oldGenAfterGcMB=" + received.get(0));   // 로그에 찍힌 값과 같은 값
        }

        @Test
        void 리스너가_예외를_던져도_스케줄러는_삼키고_에러_로그만_남긴다() {
            // given
            OldGenAfterGcListener failing = mb -> { throw new IllegalStateException("dump failed"); };
            HeapHistogramScheduler scheduler = new HeapHistogramScheduler(
                    ManagementFactory.getPlatformMBeanServer(), 5, List.of(failing));

            // when & then
            assertThatCode(scheduler::logHistogram).doesNotThrowAnyException();
            assertThat(logs.list).hasSize(2);                               // 히스토그램 WARN + 리스너 ERROR
            assertThat(logs.list.get(0).getLevel()).isEqualTo(Level.WARN);
            assertThat(logs.list.get(1).getLevel()).isEqualTo(Level.ERROR);
            assertThat(logs.list.get(1).getFormattedMessage()).startsWith("힙 히스토그램 리스너 실패");
        }

        @Test
        void MBean_호출이_실패하면_리스너를_부르지_않는다() throws Exception {
            // given
            MBeanServer failing = mock(MBeanServer.class);
            when(failing.invoke(any(), any(), any(), any()))
                    .thenThrow(new MBeanException(new IllegalStateException("boom")));
            List<Long> received = new ArrayList<>();
            HeapHistogramScheduler scheduler = new HeapHistogramScheduler(failing, 40, List.of(received::add));

            // when
            scheduler.logHistogram();

            // then
            assertThat(received).isEmpty();
        }
    }

    @Nested
    class 실패_격리 {

        @Test
        void MBean_호출이_실패해도_예외를_삼키고_에러_로그만_남긴다() throws Exception {
            // given
            MBeanServer failing = mock(MBeanServer.class);
            when(failing.invoke(any(), any(), any(), any()))
                    .thenThrow(new MBeanException(new IllegalStateException("boom")));
            HeapHistogramScheduler scheduler = new HeapHistogramScheduler(failing, 40);

            // when / then
            assertThatCode(scheduler::logHistogram).doesNotThrowAnyException();
            assertThat(logs.list).hasSize(1);
            ILoggingEvent event = logs.list.getFirst();
            assertThat(event.getLevel()).isEqualTo(Level.ERROR);
            assertThat(event.getFormattedMessage()).isEqualTo("힙 히스토그램 실패");
            assertThat(event.getThrowableProxy()).isNotNull();
        }
    }
}
