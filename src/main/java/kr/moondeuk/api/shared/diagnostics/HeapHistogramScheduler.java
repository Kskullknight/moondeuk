package kr.moondeuk.api.shared.diagnostics;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import javax.management.MBeanServer;
import javax.management.MalformedObjectNameException;
import javax.management.ObjectName;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryPoolMXBean;
import java.lang.management.MemoryUsage;
import java.util.List;

/**
 * JVM 힙 클래스 히스토그램 주기 로거 — 운영 상주 힙 누수 추적용 진단 기능.
 *
 * 운영 이미지(JRE)에는 jcmd·jmap 이 없고 ECS exec 도 꺼져 있어 밖에서 힙을 볼 수 없다. jcmd 가 쓰는
 * DiagnosticCommand MBean 을 프로세스 안에서 직접 호출하면 같은 출력을 얻을 수 있으므로, 앱이 스스로
 * {@code GC.class_histogram}(살아 있는 객체만 — Full GC 동반)과 {@code GC.heap_info} 를 주기적으로 한 이벤트에 남긴다.
 * CloudWatch 에서 시간대별 이벤트를 나란히 놓으면 시간에 비례해 bytes 가 느는 클래스가 누수 후보다.
 *
 * - 기본 끔(app.diagnostics.heap-histogram.enabled). 실행마다 Full GC 로 1초 안팎 정지가 생기므로 운영에서 env 로만 켠다.
 * - Boot 기본 단일 스케줄러 스레드를 리마인더·푸시와 공유한다 — 호출은 수 초 안에 끝나야 하고 예외는 여기서 삼킨다.
 * - 로그에는 클래스 이름·인스턴스 수·바이트만 담긴다(사용자 데이터 없음, LOGGING.md 규칙 1).
 * - 상위 N줄만 남긴다 — CloudWatch 이벤트 한도(256KB)와 Loki 배치 크기를 고려해 기본 40줄(≈4KB).
 */
@Slf4j
@Component
@ConditionalOnProperty(name = "app.diagnostics.heap-histogram.enabled", havingValue = "true")
public class HeapHistogramScheduler {

    static final ObjectName DIAGNOSTIC_COMMAND = diagnosticCommandName();
    private static final String[] NO_ARGS = new String[0];
    private static final String[] STRING_ARRAY_SIGNATURE = {String[].class.getName()};

    private final MBeanServer mBeanServer;
    private final int topLines;
    private final List<OldGenAfterGcListener> listeners;

    // 리스너는 선택 빈(힙 덤프 트리거 등, DEV-625) — 없으면 빈 목록
    @Autowired
    public HeapHistogramScheduler(@Value("${app.diagnostics.heap-histogram.top-lines}") int topLines,
                                  ObjectProvider<OldGenAfterGcListener> listeners) {
        this(ManagementFactory.getPlatformMBeanServer(), topLines, listeners.orderedStream().toList());
    }

    HeapHistogramScheduler(MBeanServer mBeanServer, int topLines) {
        this(mBeanServer, topLines, List.of());
    }

    HeapHistogramScheduler(MBeanServer mBeanServer, int topLines, List<OldGenAfterGcListener> listeners) {
        if (topLines <= 0) {
            throw new IllegalArgumentException("app.diagnostics.heap-histogram.top-lines 는 1 이상이어야 합니다: " + topLines);
        }
        this.mBeanServer = mBeanServer;
        this.topLines = topLines;
        this.listeners = List.copyOf(listeners);
    }

    @Scheduled(fixedDelayString = "${app.diagnostics.heap-histogram.interval}",
            initialDelayString = "${app.diagnostics.heap-histogram.initial-delay}")
    public void logHistogram() {
        long start = System.nanoTime();
        try {
            // 히스토그램이 Full GC 를 먼저 돌리므로, 그 뒤에 읽는 Old Gen collectionUsage 는 "GC 직후 살아남은 양"이다
            String histogram = invoke("gcClassHistogram", new Object[]{NO_ARGS}, STRING_ARRAY_SIGNATURE);
            String heapInfo = invoke("gcHeapInfo", new Object[]{NO_ARGS}, STRING_ARRAY_SIGNATURE);
            long elapsedMs = (System.nanoTime() - start) / 1_000_000;
            long oldGenAfterGcMb = oldGenAfterGcMb();
            log.warn("힙 히스토그램 [oldGenAfterGcMB={}, elapsedMs={}, topLines={}]\n{}\n{}",
                    oldGenAfterGcMb, elapsedMs, topLines, topLines(histogram, topLines), heapInfo.strip());
            notifyListeners(oldGenAfterGcMb);
        } catch (Exception e) {
            log.error("힙 히스토그램 실패", e);
        }
    }

    // 히스토그램이 성공해 Full GC 직후 값을 쥔 경우에만 호출. 리스너 하나가 실패해도 나머지는 계속 부른다.
    private void notifyListeners(long oldGenAfterGcMb) {
        for (OldGenAfterGcListener listener : listeners) {
            try {
                listener.onOldGenAfterGc(oldGenAfterGcMb);
            } catch (Exception e) {
                log.error("힙 히스토그램 리스너 실패 [listener={}, oldGenAfterGcMB={}]",
                        listener.getClass().getSimpleName(), oldGenAfterGcMb, e);
            }
        }
    }

    private String invoke(String operation, Object[] params, String[] signature) throws Exception {
        return (String) mBeanServer.invoke(DIAGNOSTIC_COMMAND, operation, params, signature);
    }

    // 헤더 2줄(" num  #instances ..." / "----") 다음부터 상위 n 개 행만 남긴다 — 출력이 더 짧으면 그대로
    static String topLines(String histogram, int n) {
        int headerLines = 2;
        return histogram.stripTrailing().lines().limit(headerLines + n).reduce((a, b) -> a + "\n" + b).orElse("");
    }

    // Prometheus jvm_gc_live_data_size 와 대조용. G1 이 아니거나 풀을 못 찾으면 -1
    private static long oldGenAfterGcMb() {
        for (MemoryPoolMXBean pool : ManagementFactory.getMemoryPoolMXBeans()) {
            if (pool.getName().contains("Old Gen")) {
                MemoryUsage usage = pool.getCollectionUsage();
                return usage == null ? -1 : usage.getUsed() / (1024 * 1024);
            }
        }
        return -1;
    }

    private static ObjectName diagnosticCommandName() {
        try {
            return new ObjectName("com.sun.management:type=DiagnosticCommand");
        } catch (MalformedObjectNameException e) {
            throw new IllegalStateException(e);
        }
    }
}
