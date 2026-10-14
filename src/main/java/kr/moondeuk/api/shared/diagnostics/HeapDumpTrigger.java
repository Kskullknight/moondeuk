package kr.moondeuk.api.shared.diagnostics;

import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.lang.Nullable;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.TreeMap;

/**
 * 힙 덤프를 언제 뜰지 정하는 트리거(DEV-625).
 *
 * 1) Old Gen 계단식 임계치: {@link HeapHistogramScheduler} 가 Full GC 직후 잰 Old Gen 이 아직 안 찍은 임계치를 넘으면 그 자리에서 덤프.
 *    임계치마다 1회 — 예: {@code 300,500} 이면 300 을 처음 넘을 때 한 장, 500 을 처음 넘을 때 한 장. 두 장을 MAT 에서 비교하면
 *    "그 사이에 자란 객체"만 바로 추려진다. 한 번에 여러 단계를 뛰어넘으면 한 장만 찍고 그 단계들을 모두 소진한다.
 *    히스토그램이 꺼져 있으면({@code HEAP_HISTOGRAM_ENABLED=false}) 이 경로는 동작하지 않는다.
 * 2) 기동 후 지연: {@code HEAP_DUMP_STARTUP_DELAY} 가 있으면 그 시간 뒤 무조건 1회(베이스라인 비교용). 비우면 없음.
 *
 * 실패한 단계는 재시도하지 않는다 — 덤프마다 Full GC 와 수 초~수십 초 정지가 따르므로 매시간 반복하면 운영 영향이 크다.
 * 다음 단계는 독립적으로 시도되고, 원인(IAM·디스크)을 고친 뒤 재배포하면 처음부터 다시 시작한다.
 */
@Slf4j
@Component
@ConditionalOnProperty(name = "app.diagnostics.heap-dump.enabled", havingValue = "true")
public class HeapDumpTrigger implements OldGenAfterGcListener {

    static final String REASON_STARTUP = "startup";

    private final HeapDumpUploader uploader;
    private final TaskScheduler taskScheduler;
    private final @Nullable Duration startupDelay;
    // 임계치(MB) → 소진 여부. 오름차순 유지, 생성 시 중복 제거. 스케줄러 단일 스레드에서만 바뀌지만 방어적으로 동기화한다.
    private final TreeMap<Long, Boolean> thresholds = new TreeMap<>();

    // startup-delay 는 비우면 null(기동 덤프 없음) — Boot 의 String→Duration 변환이 빈 문자열을 null 로 돌린다
    @Autowired
    public HeapDumpTrigger(HeapDumpUploader uploader,
                           TaskScheduler taskScheduler,
                           @Value("${app.diagnostics.heap-dump.old-gen-thresholds-mb}") List<Long> thresholdsMb,
                           @Value("${app.diagnostics.heap-dump.startup-delay:#{null}}") @Nullable Duration startupDelay) {
        if (thresholdsMb == null || thresholdsMb.isEmpty() || thresholdsMb.stream().anyMatch(mb -> mb == null || mb <= 0)) {
            throw new IllegalArgumentException("app.diagnostics.heap-dump.old-gen-thresholds-mb 는 1 이상인 값 하나 이상이어야 합니다: " + thresholdsMb);
        }
        this.uploader = uploader;
        this.taskScheduler = taskScheduler;
        this.startupDelay = startupDelay;
        thresholdsMb.forEach(mb -> thresholds.put(mb, false));
    }

    /** 설정된 임계치(MB), 오름차순·중복 제거. 배선 검증용. */
    public List<Long> thresholdsMb() {
        return List.copyOf(thresholds.keySet());
    }

    @PostConstruct
    void scheduleStartupDump() {
        if (startupDelay == null) {
            return;
        }
        taskScheduler.schedule(() -> dump(REASON_STARTUP), Instant.now().plus(startupDelay));
        log.warn("힙 덤프 기동 후 1회 예약 [startupDelay={}]", startupDelay);
    }

    @Override
    public void onOldGenAfterGc(long oldGenAfterGcMb) {
        Long reached = consumeReachedThresholds(oldGenAfterGcMb);   // -1(측정 불가)은 어떤 임계치에도 못 미친다
        if (reached == null) {
            return;
        }
        log.warn("힙 덤프 임계치 도달 [oldGenAfterGcMB={}, thresholdMb={}, remainingThresholdsMb={}]",
                oldGenAfterGcMb, reached, remainingThresholds());
        dump("old-gen-" + reached + "mb");
    }

    // 아직 안 찍은 임계치 중 현재 값 이하인 것을 전부 소진하고, 그중 가장 높은 값을 돌려준다. 없으면 null.
    private synchronized @Nullable Long consumeReachedThresholds(long oldGenAfterGcMb) {
        Long highest = null;
        for (var entry : thresholds.headMap(oldGenAfterGcMb, true).entrySet()) {
            if (!entry.getValue()) {
                entry.setValue(true);
                highest = entry.getKey();
            }
        }
        return highest;
    }

    private synchronized List<Long> remainingThresholds() {
        return thresholds.entrySet().stream().filter(e -> !e.getValue()).map(java.util.Map.Entry::getKey).toList();
    }

    private void dump(String reason) {
        try {
            uploader.dumpAndUpload(reason);
        } catch (Exception e) {
            log.error("힙 덤프 실패 [reason={}]", reason, e);
        }
    }
}
