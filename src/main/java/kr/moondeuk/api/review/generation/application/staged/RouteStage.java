package kr.moondeuk.api.review.generation.application.staged;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import io.micrometer.core.instrument.MeterRegistry;
import io.opentelemetry.context.Context;
import kr.moondeuk.api.review.generation.application.dto.LlmCallRecord;
import kr.moondeuk.api.review.generation.domain.TokenEstimator;
import kr.moondeuk.api.review.generation.infrastructure.ai.GenerationRetry;
import kr.moondeuk.api.review.generation.infrastructure.ai.LlmClient;
import kr.moondeuk.api.review.generation.infrastructure.ai.LlmConcurrencyLimiter;
import kr.moondeuk.api.review.generation.infrastructure.ai.LlmSchemas;
import kr.moondeuk.api.review.topic.domain.KnowledgeType;
import lombok.extern.slf4j.Slf4j;

// 청크 지식 유형 분류(DEV-630) — 청크 원문을 route 프롬프트로 STAGED_ROUTE_SCHEMA 구조화 호출해 KnowledgeType 하나와 사유를 받는다.
// 재시도: 429·5xx·연결 오류는 LlmClient 안의 GenerationRetry 가 이미 한다(여기서 겹치면 호출이 곱으로 늘어난다). 그것이 못 잡는
// 두 경우 — 5종 밖의 값(또는 읽을 수 없는 응답)과 타임아웃 — 만 여기서 최대 MAX_RETRIES 회 다시 부른다(사용자 결정 2026-10-20).
// 다 실패하거나 그 밖의 예외면 PROCESS 로 폴백한다 — PROCESS 묶음이 현행 프롬프트라 폴백 동작이 오늘과 같고, 청크는 실패시키지 않는다.
// 시도마다 limiter.run 을 따로 잡아 재시도 사이에 퍼밋을 쥐고 있지 않는다.
// 호출 제한 시간(callTimeout, 기본 30초 — 사용자 결정 2026-10-21): 클라이언트 읽기 타임아웃(3분)은 전역이라, 그대로 두면 벤더가 멈췄을 때
// 3회 × 3분 = 9분 동안 퍼밋을 쥔다. 그래서 호출을 가상 스레드에서 돌리고 제한 시간이 지나면 그 스레드를 인터럽트(소켓 대기를 끊는다)해
// 타임아웃으로 처리한다 — 최악의 경우 청크당 약 90초.
@Slf4j
@Component
public class RouteStage {

    static final String KIND = "route";
    static final String SCHEMA_NAME = "knowledge_type";
    static final String FALLBACK_METRIC = "quiz.generation.route.fallback";
    static final int MAX_RETRIES = 2;
    // 응답은 짧지만 OpenAI reasoning 모델은 reasoning 토큰이 상한에 포함된다 — 폴더 제목과 같은 여유(DEV-596)
    static final int MAX_OUTPUT_TOKENS = 2048;
    static final KnowledgeType FALLBACK = KnowledgeType.PROCESS;
    static final Duration DEFAULT_CALL_TIMEOUT = Duration.ofSeconds(30);
    // 폴백한 청크의 routeReason 접두사 — 비교 화면이 폴백 수를 셀 때 쓴다
    public static final String FALLBACK_REASON_PREFIX = "분류 실패";

    private final LlmClient llmClient;
    private final LlmConcurrencyLimiter limiter;
    private final MeterRegistry meterRegistry;
    private final Duration callTimeout;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public RouteStage(LlmClient llmClient, LlmConcurrencyLimiter limiter, MeterRegistry meterRegistry) {
        this(llmClient, limiter, meterRegistry, DEFAULT_CALL_TIMEOUT);
    }

    @Autowired
    public RouteStage(LlmClient llmClient, LlmConcurrencyLimiter limiter, MeterRegistry meterRegistry,
                      @Value("${app.review.generation.staged.router.call-timeout:PT30S}") Duration callTimeout) {
        this.llmClient = llmClient;
        this.limiter = limiter;
        this.meterRegistry = meterRegistry;
        this.callTimeout = callTimeout;
    }

    // fallback 이면 knowledgeType 은 PROCESS, reason 은 폴백 사유. calls 는 시도마다 하나(실패한 시도는 출력 토큰 0)
    public record Result(KnowledgeType knowledgeType, String reason, boolean fallback, List<LlmCallRecord> calls) {
        public Result {
            calls = List.copyOf(calls);
        }
    }

    public Result run(String document, String routeSystem, String routeUser, String modelId, int chunkIndex) {
        String userPrompt = PromptText.render(routeUser, Map.of("document", document));
        int inputTokens = TokenEstimator.estimateTokens(userPrompt);
        List<LlmCallRecord> calls = new ArrayList<>();
        String lastFailure = null;
        for (int attempt = 0; attempt <= MAX_RETRIES; attempt++) {
            long start = System.nanoTime();
            String response;
            try {
                response = limiter.run(() -> callWithTimeout(() -> llmClient.completeStructured(modelId, routeSystem,
                        userPrompt, SCHEMA_NAME, LlmSchemas.STAGED_ROUTE_SCHEMA, MAX_OUTPUT_TOKENS)));
            } catch (RuntimeException e) {
                calls.add(new LlmCallRecord(KIND, chunkIndex, modelId, inputTokens, 0, elapsed(start)));
                if (e instanceof CallTimeoutException || GenerationRetry.isTimeout(e)) {
                    lastFailure = "timeout";
                    log.warn("단계 파이프라인 분류 타임아웃 [chunk={}, attempt={}]", chunkIndex, attempt + 1);
                    continue;
                }
                return fallback(chunkIndex, "error", e.getClass().getSimpleName(), calls);
            }
            calls.add(new LlmCallRecord(KIND, chunkIndex, modelId, inputTokens,
                    TokenEstimator.estimateTokens(response), elapsed(start)));
            Parsed parsed = parse(response);
            if (parsed != null) {
                log.info("단계 파이프라인 분류 [chunk={}, type={}, attempts={}, model={}]", chunkIndex,
                        parsed.type(), attempt + 1, modelId);
                return new Result(parsed.type(), parsed.reason(), false, calls);
            }
            lastFailure = "invalid_value";
            log.warn("단계 파이프라인 분류 값 범위 밖 [chunk={}, attempt={}, response={}]", chunkIndex, attempt + 1,
                    response);
        }
        return fallback(chunkIndex, lastFailure, lastFailure, calls);
    }

    // 제한 시간 안에 끝나지 않으면 호출 스레드를 인터럽트하고 CallTimeoutException — 호출 예외는 그대로 다시 던진다.
    // 호출 스레드에 OTel 컨텍스트를 넘긴다(DEV-703) — 안 넘기면 분류 LLM 스팬이 파일 트레이스 밖의 루트 트레이스가 된다
    private String callWithTimeout(Supplier<String> call) {
        CompletableFuture<String> result = new CompletableFuture<>();
        Thread worker = Thread.ofVirtual().name("route-call").start(Context.current().wrap(() -> {
            try {
                result.complete(call.get());
            } catch (Throwable e) {
                result.completeExceptionally(e);
            }
        }));
        try {
            return result.get(callTimeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            worker.interrupt();
            throw new CallTimeoutException(callTimeout);
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof RuntimeException runtime) {
                throw runtime;
            }
            throw new IllegalStateException(cause);
        } catch (InterruptedException e) {
            worker.interrupt();
            Thread.currentThread().interrupt();
            throw new IllegalStateException("분류 호출 대기 중 인터럽트", e);
        }
    }

    static final class CallTimeoutException extends RuntimeException {
        CallTimeoutException(Duration timeout) {
            super("분류 호출이 " + timeout.toSeconds() + "초 안에 끝나지 않음");
        }
    }

    private Result fallback(int chunkIndex, String reason, String detail, List<LlmCallRecord> calls) {
        meterRegistry.counter(FALLBACK_METRIC, "reason", reason).increment();
        log.warn("단계 파이프라인 분류 폴백 → {} [chunk={}, reason={}, detail={}, calls={}]", FALLBACK, chunkIndex, reason,
                detail, calls.size());
        return new Result(FALLBACK, FALLBACK_REASON_PREFIX + "(" + detail + ") — " + FALLBACK + " 로 진행", true, calls);
    }

    private record Parsed(KnowledgeType type, String reason) {
    }

    // 읽을 수 없거나 5종 밖이면 null — 대소문자·앞뒤 공백 차이는 받아들인다
    private Parsed parse(String response) {
        try {
            JsonNode root = objectMapper.readTree(response);
            JsonNode type = root == null ? null : root.get("knowledgeType");
            if (type == null || !type.isTextual()) {
                return null;
            }
            KnowledgeType knowledgeType = KnowledgeType.valueOf(type.asText().strip().toUpperCase(Locale.ROOT));
            JsonNode reason = root.get("reason");
            return new Parsed(knowledgeType, reason != null && reason.isTextual() ? reason.asText().strip() : "");
        } catch (Exception e) {
            return null;
        }
    }

    private static long elapsed(long startNanos) {
        return (System.nanoTime() - startNanos) / 1_000_000;
    }
}
