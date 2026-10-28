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
import java.util.concurrent.ScheduledFuture;

/**
 * 상주 힙(live set) 증가를 따라가며 힙 덤프를 뜨는 트리거(DEV-625).
 *
 * 1) live set 증가량: {@link HeapHistogramScheduler} 가 1시간마다 Full GC 직후 잰 Old Gen 을 입력으로 받는다.
 *    첫 측정값이 기준점. 측정값이 "기준점 + step" 이상이면 바로 찍지 않고 후보로만 두었다가, 다음 측정도 같은 기준 이상이면
 *    그때 덤프하고 기준점을 그 값으로 옮긴다. 다음 측정이 기준 아래로 돌아오면 후보를 버린다.
 *    — 생성 잡 진행 중 피크(PDF 바이트 수백 MB)가 정각 측정에 한 번 걸리더라도 누수 사진 단계를 소진하지 못하게 하는 장치.
 *      피크가 1시간 간격 측정 두 번에 연속으로 걸릴 확률은 낮다. 비용은 1시간 지연.
 *    기준점을 덤프 시점 값으로 옮기므로 재기동 후 출발점이 어디든 step 간격으로 사진이 남고, 인접한 두 장을 MAT 로 비교하면
 *    "그 사이에 자란 객체"만 추려진다. 상한 횟수에 닿으면 멈춘다(0 이면 이 경로 끔).
 *    히스토그램이 꺼져 있으면({@code HEAP_HISTOGRAM_ENABLED=false}) 이 경로는 동작하지 않는다.
 * 2) 기동 후 지연: {@code HEAP_DUMP_STARTUP_DELAY} 가 있으면 그 시간 뒤 무조건 1회(베이스라인 비교용). 비우면 없음. 상한에 안 센다.
 * 3) 고정 주기: {@code HEAP_DUMP_FIXED_INTERVAL} 이 있으면 기동 후 한 주기 뒤부터 조건 없이 주기마다 1회, 상한 횟수까지. dev 전용 —
 *    덤프마다 JVM 이 멈추므로 운영에선 켜지 않는다. 직전 덤프가 끝난 뒤부터 주기를 재서(고정 지연) 덤프가 겹치지 않는다. 비우면 없음.
 *
 * 실패한 단계는 재시도하지 않는다 — 덤프마다 Full GC 와 수 초~수십 초 정지가 따르므로 매시간 반복하면 운영 영향이 크다.
 * 실패해도 기준점은 옮겨 다음 단계로 넘어가고, 원인(IAM·디스크)을 고친 뒤 재배포하면 처음부터 다시 시작한다.
 * 잡 진행 중 피크(운영 실측 Old Gen 600~700MB)는 일부러 잡지 않는다 — 그 시점 live 덤프는 수백 MB 를 써야 해서 0.5 vCPU 에선 헬스체크를 넘길 수 있다.
 */
@Slf4j
@Component
@ConditionalOnProperty(name = "app.diagnostics.heap-dump.enabled", havingValue = "true")
public class HeapDumpTrigger implements OldGenAfterGcListener {

    static final String REASON_STARTUP = "startup";
    static final String REASON_FIXED_PREFIX = "fixed-";

    private final HeapDumpUploader uploader;
    private final TaskScheduler taskScheduler;
    private final long liveSetStepMb;
    private final int liveSetMaxDumps;
    private final @Nullable Duration startupDelay;
    private final @Nullable Duration fixedInterval;
    private final int fixedMaxDumps;

    // 스케줄러 단일 스레드에서만 바뀌지만 방어적으로 동기화한다
    private @Nullable Long baselineMb;
    private boolean candidate;
    private int dumps;
    private int fixedDumps;
    private @Nullable ScheduledFuture<?> fixedSchedule;

    // startup-delay 는 비우면 null(기동 덤프 없음) — Boot 의 String→Duration 변환이 빈 문자열을 null 로 돌린다
    @Autowired
    public HeapDumpTrigger(HeapDumpUploader uploader,
                           TaskScheduler taskScheduler,
                           @Value("${app.diagnostics.heap-dump.live-set-step-mb}") long liveSetStepMb,
                           @Value("${app.diagnostics.heap-dump.live-set-max-dumps}") int liveSetMaxDumps,
                           @Value("${app.diagnostics.heap-dump.startup-delay:#{null}}") @Nullable Duration startupDelay,
                           @Value("${app.diagnostics.heap-dump.fixed-interval:#{null}}") @Nullable Duration fixedInterval,
                           @Value("${app.diagnostics.heap-dump.fixed-max-dumps}") int fixedMaxDumps) {
        if (liveSetStepMb <= 0) {
            throw new IllegalArgumentException("app.diagnostics.heap-dump.live-set-step-mb 는 1 이상이어야 합니다: " + liveSetStepMb);
        }
        if (liveSetMaxDumps < 0) {
            throw new IllegalArgumentException("app.diagnostics.heap-dump.live-set-max-dumps 는 0 이상이어야 합니다: " + liveSetMaxDumps);
        }
        if (fixedInterval != null && !fixedInterval.isPositive()) {
            throw new IllegalArgumentException("app.diagnostics.heap-dump.fixed-interval 은 0 보다 커야 합니다: " + fixedInterval);
        }
        if (fixedMaxDumps < 0) {
            throw new IllegalArgumentException("app.diagnostics.heap-dump.fixed-max-dumps 는 0 이상이어야 합니다: " + fixedMaxDumps);
        }
        this.uploader = uploader;
        this.taskScheduler = taskScheduler;
        this.liveSetStepMb = liveSetStepMb;
        this.liveSetMaxDumps = liveSetMaxDumps;
        this.startupDelay = startupDelay;
        this.fixedInterval = fixedInterval;
        this.fixedMaxDumps = fixedMaxDumps;
    }

    HeapDumpTrigger(HeapDumpUploader uploader, TaskScheduler taskScheduler, long liveSetStepMb, int liveSetMaxDumps,
                    @Nullable Duration startupDelay) {
        this(uploader, taskScheduler, liveSetStepMb, liveSetMaxDumps, startupDelay, null, 0);
    }

    /** 현재 기준점(MB). 첫 측정 전엔 null. 배선·상태 검증용. */
    public synchronized @Nullable Long baselineMb() {
        return baselineMb;
    }

    /** 직전 측정이 "기준점 + step" 이상이어서 다음 측정의 확인을 기다리는 중인지. */
    public synchronized boolean candidate() {
        return candidate;
    }

    public long liveSetStepMb() {
        return liveSetStepMb;
    }

    public int liveSetMaxDumps() {
        return liveSetMaxDumps;
    }

    @PostConstruct
    void scheduleStartupDump() {
        if (startupDelay == null) {
            return;
        }
        taskScheduler.schedule(() -> dump(REASON_STARTUP), Instant.now().plus(startupDelay));
        log.warn("힙 덤프 기동 후 1회 예약 [startupDelay={}]", startupDelay);
    }

    @PostConstruct
    void scheduleFixedIntervalDumps() {
        if (fixedInterval == null || fixedMaxDumps == 0) {
            return;
        }
        ScheduledFuture<?> schedule = taskScheduler.scheduleWithFixedDelay(this::fixedDump, Instant.now().plus(fixedInterval), fixedInterval);
        synchronized (this) {
            fixedSchedule = schedule;
        }
        log.warn("힙 덤프 고정 주기 예약 [interval={}, maxDumps={}]", fixedInterval, fixedMaxDumps);
    }

    private void fixedDump() {
        String reason;
        synchronized (this) {
            if (fixedDumps >= fixedMaxDumps) {          // 취소 전에 이미 큐에 오른 실행
                return;
            }
            fixedDumps++;
            reason = REASON_FIXED_PREFIX + fixedDumps;
        }
        dump(reason);
        synchronized (this) {
            if (fixedDumps >= fixedMaxDumps && fixedSchedule != null) {
                fixedSchedule.cancel(false);        // 마지막 덤프 뒤 바로 멈춘다
                log.warn("힙 덤프 고정 주기 종료 [dumps={}/{}]", fixedDumps, fixedMaxDumps);
            }
        }
    }

    @Override
    public void onOldGenAfterGc(long oldGenAfterGcMb) {
        String reason = evaluate(oldGenAfterGcMb);
        if (reason != null) {
            dump(reason);
        }
    }

    // 상태 전이만 동기화하고 덤프(수 초~수십 초)는 락 밖에서 한다. 덤프할 차례면 사유를, 아니면 null 을 돌려준다.
    private synchronized @Nullable String evaluate(long oldGenAfterGcMb) {
        if (oldGenAfterGcMb < 0) {                          // 측정 불가 — 기준점·후보 상태를 건드리지 않는다
            return null;
        }
        if (baselineMb == null) {
            baselineMb = oldGenAfterGcMb;
            log.warn("힙 덤프 live set 기준점 설정 [baselineMb={}, stepMb={}, maxDumps={}]", baselineMb, liveSetStepMb, liveSetMaxDumps);
            return null;
        }
        if (dumps >= liveSetMaxDumps) {
            return null;
        }
        long mark = baselineMb + liveSetStepMb;
        if (oldGenAfterGcMb < mark) {
            if (candidate) {
                log.warn("힙 덤프 live set 후보 취소 — 기준 아래로 복귀 [oldGenAfterGcMB={}, markMb={}]", oldGenAfterGcMb, mark);
                candidate = false;
            }
            return null;
        }
        if (!candidate) {
            candidate = true;
            log.warn("힙 덤프 live set 후보 — 다음 측정에서 확인 [oldGenAfterGcMB={}, markMb={}]", oldGenAfterGcMb, mark);
            return null;
        }
        candidate = false;
        dumps++;
        baselineMb = oldGenAfterGcMb;
        log.warn("힙 덤프 live set 증가 확인 [oldGenAfterGcMB={}, markMb={}, dumps={}/{}]", oldGenAfterGcMb, mark, dumps, liveSetMaxDumps);
        return "live-set-" + oldGenAfterGcMb + "mb";
    }

    private void dump(String reason) {
        try {
            uploader.dumpAndUpload(reason);
        } catch (Exception e) {
            log.error("힙 덤프 실패 [reason={}]", reason, e);
        }
    }
}
