package kr.moondeuk.api.review.generation.infrastructure.ai;

import java.util.concurrent.Semaphore;
import java.util.function.Supplier;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

// 임베딩(Titan) 전용 동시 호출 상한(DEV-695) — LlmConcurrencyLimiter 와 별개의 JVM 전역 세마포어.
// 임베딩은 문장마다 한 번씩 부르는 짧은 호출(평균 0.4초)이라 전사·생성 LLM 호출(15~30초)과 같은 자리를 두고 줄 서면 대기가 호출의
// 수십 배가 된다(L3_125 실측: 자리 대기 평균 10.6초, 임베딩 시간의 96%). 그동안 청킹이 멈춰 개념·생성이 늦게 시작한다.
// 연결 풀 고갈 방지(DEV-442)는 그대로다 — Bedrock 풀(BEDROCK_MAX_CONNECTIONS 64) 안에서 LLM 상한 + 이 상한이 넉넉히 들어간다.
// 값은 EMBEDDING_MAX_CONCURRENCY. 올리면 Titan 계정 호출 한도(스로틀)에 먼저 닿는지 본다 — quiz.generation.embedding{part=wait|call}.
@Component
public class EmbeddingConcurrencyLimiter {

    private final Semaphore permits;
    private final int maxConcurrency;

    public EmbeddingConcurrencyLimiter(@Value("${app.ai.embedding.max-concurrency:8}") int maxConcurrency) {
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
