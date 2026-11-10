package kr.moondeuk.api.review.generation.infrastructure.ai;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.concurrent.Semaphore;
import java.util.function.Supplier;

// LLM 리프 호출의 동시 호출 상한 — Bedrock·OpenAI 공통, JVM 전역 세마포어 하나(DEV-610 에서 BedrockConcurrencyLimiter 를 개명).
// 시작은 청킹 실험 팬아웃의 Bedrock SDK 연결 풀 고갈 방지였다(DEV-442, "Timeout waiting for connection from pool" 실측) —
// 가상 스레드 실행기는 무제한이라 실행기를 줄이는 대신 벤더로 나가는 문턱에서 막는다. 지금은 운영 생성 경로(전사·개념 추출·
// 클러스터 생성·폴더 제목)와 OpenAI 호출(DEV-590)도 같은 문턱을 공유한다. 임베딩은 EmbeddingConcurrencyLimiter 로 따로 뺐다(DEV-695).
// 부하테스트 B(DEV-524, 2026-10-07)에서 생성 처리량 정점이 이 퍼밋 수로 결정됐다. 값은 LLM_MAX_CONCURRENCY 로 조정하되 힙과 함께 —
// 벤더 한도(OpenAI Launch 티어 luna 10M TPM)는 제약이 아니고 다음 천장은 앱 힙(생성 1건 진행 중 약 80MB)이다.
@Component
public class LlmConcurrencyLimiter {

    private final Semaphore permits;
    private final int maxConcurrency;

    public LlmConcurrencyLimiter(@Value("${app.ai.llm.max-concurrency:8}") int maxConcurrency) {
        if (maxConcurrency <= 0) {
            throw new IllegalArgumentException("max-concurrency는 1 이상이어야 합니다: " + maxConcurrency);
        }
        this.permits = new Semaphore(maxConcurrency, true);
        this.maxConcurrency = maxConcurrency;
    }

    public <T> T run(Supplier<T> call) {
        permits.acquireUninterruptibly();
        try {
            return call.get();
        } finally {
            permits.release();
        }
    }

    // 자리 사용 지표(ConcurrencyLimiterMetrics, DEV-695)
    public int max() {
        return maxConcurrency;
    }

    public int inUse() {
        return maxConcurrency - permits.availablePermits();
    }

    public int waiting() {
        return permits.getQueueLength();
    }
}
