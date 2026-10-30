package kr.moondeuk.api.review.generation.application;

import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

// 파일 단위 무거운 작업의 동시 실행 상한 — JVM 전역 세마포어 하나(DEV-615).
// 2026-10-09 prod OOM: 한 잡의 스캔 PDF 3개가 동시에 슬라이싱·렌더되며 힙 상한을 넘었다. 원본 byte[] 2벌·PDFBox 디코딩
// 이미지 SoftReference 캐시·창 직렬화/렌더 버퍼가 전부 파일 하나당 비용인데 파일 팬아웃(QuizGenerationService)에는 상한이
// 없었다(2026-09-30 "LLM 리미터 하나로" 결정은 LLM 리프 호출만 묶는다). 재현 런(DEV-614)에서 동시 3 → Full GC 31회,
// 동시 1 → 0회·더 빠름.
// LlmConcurrencyLimiter 와 반드시 별개여야 한다 — 바깥에서 LLM 퍼밋을 쥔 채 안쪽 LLM 호출이 다시 퍼밋을 기다리면 데드락.
// 감싸는 구간은 PDF 슬라이싱(PdfSlicingService.slice)만이다 — 부하테스트(DEV-615, 2026-10-12)에서 슬라이싱만 / 파일 전체 /
// 전사까지 세 위치를 비교한 결과 메모리는 셋 다 합격(Full GC 0~2회)이고 차이는 지연이었다: 슬라이싱만이 가장 빠르고
// 처리량이 가장 높았다(파일 전체는 LLM 응답 대기 중에도 퍼밋을 쥐어 다른 잡이 줄을 선다). 값은 1 — 0.5 vCPU 에서는
// 슬라이싱을 겹쳐도 CPU 를 나눌 뿐 GC 만 늘어 동시 1이 동시 3보다 빨랐다(DEV-614). 태스크 사양이 커지면 다시 잰다.
// 관측: file.fanout.wait(퍼밋 대기 시간 타이머) · file.fanout.active(진행 중) · file.fanout.queued(대기 중) — 상한을 어디에
// 걸었느냐의 지연 비용은 "얼마나 기다렸나"로 읽는다. Prometheus 에선 file_fanout_wait_seconds_{count,sum,max} 등.
@Component
public class FileFanoutLimiter {

    private final Semaphore permits;
    private final Timer waitTimer;
    private final AtomicInteger active = new AtomicInteger();
    private final AtomicInteger queued = new AtomicInteger();

    @Autowired
    public FileFanoutLimiter(@Value("${app.review.generation.file-fanout.max-concurrency}") int maxConcurrency,
                             MeterRegistry meterRegistry) {
        if (maxConcurrency <= 0) {
            throw new IllegalArgumentException("file-fanout.max-concurrency 는 1 이상이어야 합니다: " + maxConcurrency);
        }
        this.permits = new Semaphore(maxConcurrency, true);
        this.waitTimer = Timer.builder("file.fanout.wait")
                .description("파일 팬아웃 퍼밋을 기다린 시간")
                .register(meterRegistry);
        Gauge.builder("file.fanout.active", active, AtomicInteger::get)
                .description("파일 팬아웃 퍼밋을 쥐고 진행 중인 작업 수").register(meterRegistry);
        Gauge.builder("file.fanout.queued", queued, AtomicInteger::get)
                .description("파일 팬아웃 퍼밋을 기다리는 작업 수").register(meterRegistry);
    }

    // 메트릭을 수집하지 않는 단순 사용(테스트 조립) — 운영은 Spring 이 MeterRegistry 를 주입한다
    public FileFanoutLimiter(int maxConcurrency) {
        this(maxConcurrency, new SimpleMeterRegistry());
    }

    public <T> T run(Supplier<T> call) {
        long waitStart = System.nanoTime();
        queued.incrementAndGet();
        try {
            permits.acquireUninterruptibly();
        } finally {
            queued.decrementAndGet();
        }
        waitTimer.record(System.nanoTime() - waitStart, TimeUnit.NANOSECONDS);
        active.incrementAndGet();
        try {
            return call.get();
        } finally {
            active.decrementAndGet();
            permits.release();
        }
    }
}
