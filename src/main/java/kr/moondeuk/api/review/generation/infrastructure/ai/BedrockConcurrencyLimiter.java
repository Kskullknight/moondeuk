package kr.moondeuk.api.review.generation.infrastructure.ai;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.concurrent.Semaphore;
import java.util.function.Supplier;

// 청킹 실험 팬아웃(임베딩 배치·세그먼트 요약)의 Bedrock 동시 호출 상한 (DEV-442).
// 가상 스레드 실행기는 무제한이라 임베딩 N건 + 요약 M건 + 파이프라인 3개가 한꺼번에 나가면 SDK HTTP 연결 풀이
// 고갈된다("Timeout waiting for connection from pool" 실측). 실행기를 줄이는 대신 Bedrock으로 나가는 문턱에서 막는다.
@Component
public class BedrockConcurrencyLimiter {

    private final Semaphore permits;

    public BedrockConcurrencyLimiter(@Value("${app.ai.bedrock.sdk.max-concurrency:8}") int maxConcurrency) {
        if (maxConcurrency <= 0) {
            throw new IllegalArgumentException("max-concurrency는 1 이상이어야 합니다: " + maxConcurrency);
        }
        this.permits = new Semaphore(maxConcurrency, true);
    }

    public <T> T run(Supplier<T> call) {
        permits.acquireUninterruptibly();
        try {
            return call.get();
        } finally {
            permits.release();
        }
    }
}
