package kr.moondeuk.api.review.generation.infrastructure.ai;

import java.util.function.ToDoubleFunction;

import org.springframework.stereotype.Component;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;

// LLM·임베딩 리미터 자리 사용 지표(DEV-695) — llm.limiter.{max,in_use,waiting}{limiter=llm|embedding}.
// in_use < max 인데 큐에 대기 메시지가 있으면 큐별 동시 처리 상한 때문에 자리가 노는 것, waiting > 0 이면 자리가 모자란 것.
// 서버(태스크)마다 자기 세마포어라 대시보드는 sum 으로 합친다. 리미터 생성자는 테스트 여러 곳이 쓰므로 등록만 여기서 한다.
@Component
public class ConcurrencyLimiterMetrics {

    public ConcurrencyLimiterMetrics(LlmConcurrencyLimiter llm, EmbeddingConcurrencyLimiter embedding,
                                     MeterRegistry registry) {
        register(registry, "llm", llm, LlmConcurrencyLimiter::max, LlmConcurrencyLimiter::inUse,
                LlmConcurrencyLimiter::waiting);
        register(registry, "embedding", embedding, EmbeddingConcurrencyLimiter::max,
                EmbeddingConcurrencyLimiter::inUse, EmbeddingConcurrencyLimiter::waiting);
    }

    private static <T> void register(MeterRegistry registry, String limiter, T target, ToDoubleFunction<T> max,
                                     ToDoubleFunction<T> inUse, ToDoubleFunction<T> waiting) {
        Gauge.builder("llm.limiter.max", target, max).tag("limiter", limiter)
                .description("리미터 최대 동시 자리").register(registry);
        Gauge.builder("llm.limiter.in_use", target, inUse).tag("limiter", limiter)
                .description("지금 쓰는 자리").register(registry);
        Gauge.builder("llm.limiter.waiting", target, waiting).tag("limiter", limiter)
                .description("자리를 기다리는 호출 수").register(registry);
    }
}
