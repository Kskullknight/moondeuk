package kr.moondeuk.api.review.generation.application.staged;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import java.net.SocketTimeoutException;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicBoolean;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.ResourceAccessException;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.Tracer;
import io.opentelemetry.context.Scope;
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;
import kr.moondeuk.api.review.generation.infrastructure.ai.LlmConcurrencyLimiter;
import kr.moondeuk.api.review.topic.domain.KnowledgeType;
import kr.moondeuk.api.support.FakeLlmClient;

// 청크 지식 유형 분류(DEV-630) — 범위 밖 값·타임아웃은 최대 2회 다시 부르고, 그래도 안 되거나 그 밖의 예외면 PROCESS 로 폴백한다.
// 429·5xx·파싱 재시도는 LlmClient 안의 GenerationRetry 몫이라 여기서 겹쳐 부르지 않는다.
class RouteStageTest {

    private static final String MODEL = "test.route-model";
    private static final String DOCUMENT = "TCP 는 연결형 프로토콜이다. UDP 는 비연결형이다.";
    private static final String SYSTEM = "ROUTE-SYS";
    private static final String USER = "[문서]\n{document}";

    private FakeLlmClient llmClient;
    private SimpleMeterRegistry meterRegistry;
    private RouteStage stage;

    @BeforeEach
    void setUp() {
        llmClient = new FakeLlmClient();
        meterRegistry = new SimpleMeterRegistry();
        stage = new RouteStage(llmClient, new LlmConcurrencyLimiter(8), meterRegistry);
    }

    @Nested
    class 분류 {

        @Test
        void 응답의_트랙과_사유를_돌려준다() {
            respond("""
                    {"knowledgeType":"RULE","reason":"R"}
                    """);

            RouteStage.Result result = stage.run(DOCUMENT, SYSTEM, USER, MODEL, 1);

            assertThat(result.knowledgeType()).isEqualTo(KnowledgeType.RULE);
            assertThat(result.reason()).isEqualTo("R");
            assertThat(result.fallback()).isFalse();
            assertThat(result.calls()).singleElement().satisfies(call -> {
                assertThat(call.kind()).isEqualTo("route");
                assertThat(call.modelId()).isEqualTo(MODEL);
            });
        }

        @Test
        void 스키마는_다섯_트랙_enum을_건다() {
            respond("""
                    {"knowledgeType":"FACT","reason":"R"}
                    """);

            stage.run(DOCUMENT, SYSTEM, USER, MODEL, 1);

            assertThat(llmClient.structuredSchemas).singleElement().asString()
                    .contains("\"enum\"").contains("FACT").contains("PROCESS").contains("RULE")
                    .contains("QUANTITATIVE").contains("SCENARIO");
        }

        @Test
        void VOCAB_응답을_VOCAB으로_받는다() {
            respond("""
                    {"knowledgeType":"VOCAB","reason":"단어와 뜻 대응표"}
                    """);

            RouteStage.Result result = stage.run(DOCUMENT, SYSTEM, USER, MODEL, 1);

            assertThat(result.knowledgeType()).isEqualTo(KnowledgeType.VOCAB);
            assertThat(result.fallback()).isFalse();
        }

        @Test
        void 스키마_enum에_VOCAB이_있다() {
            respond("""
                    {"knowledgeType":"FACT","reason":"R"}
                    """);

            stage.run(DOCUMENT, SYSTEM, USER, MODEL, 1);

            assertThat(llmClient.structuredSchemas).singleElement().asString().contains("VOCAB");
        }

        @Test
        void 대소문자_공백이_달라도_받아들인다() {
            respond("""
                    {"knowledgeType":" process ","reason":"R"}
                    """);

            RouteStage.Result result = stage.run(DOCUMENT, SYSTEM, USER, MODEL, 1);

            assertThat(result.knowledgeType()).isEqualTo(KnowledgeType.PROCESS);
            assertThat(result.fallback()).isFalse();
            assertThat(llmClient.structuredPrompts).hasSize(1);
        }

        @Test
        void 출력_상한은_reasoning_토큰_여유를_둔다() {
            // OpenAI reasoning 모델은 reasoning 토큰이 출력 상한에 포함된다 — 폴더 제목(2048, DEV-596)과 같은 여유가 없으면
            // 분류가 조용히 잘려 전부 PROCESS 로 폴백한다
            respond(type("FACT"));

            stage.run(DOCUMENT, SYSTEM, USER, MODEL, 1);

            assertThat(llmClient.structuredMaxOutputTokens).singleElement().satisfies(max ->
                    assertThat(max).isGreaterThanOrEqualTo(2048));
        }

        @Test
        void 사용자_프롬프트에_청크_원문을_넣는다() {
            respond("""
                    {"knowledgeType":"FACT","reason":"R"}
                    """);

            stage.run(DOCUMENT, SYSTEM, USER, MODEL, 1);

            assertThat(llmClient.structuredPrompts).singleElement().asString().contains(DOCUMENT);
            assertThat(llmClient.structuredSystemPrompts).containsExactly(SYSTEM);
        }
    }

    @Nested
    class 재시도와_폴백 {

        @Test
        void 범위_밖_값이면_다시_부르고_성공하면_그_값을_쓴다() {
            respond(type("X"), type("FACT"));

            RouteStage.Result result = stage.run(DOCUMENT, SYSTEM, USER, MODEL, 1);

            assertThat(result.knowledgeType()).isEqualTo(KnowledgeType.FACT);
            assertThat(result.fallback()).isFalse();
            assertThat(llmClient.structuredPrompts).hasSize(2);
            assertThat(result.calls()).hasSize(2);
        }

        @Test
        void 범위_밖_값이_세_번이면_PROCESS로_폴백한다() {
            respond(type("X"), type("Y"), type("Z"));

            RouteStage.Result result = stage.run(DOCUMENT, SYSTEM, USER, MODEL, 1);

            assertThat(result.knowledgeType()).isEqualTo(KnowledgeType.PROCESS);
            assertThat(result.fallback()).isTrue();
            assertThat(llmClient.structuredPrompts).hasSize(3);
            assertThat(fallbacks("invalid_value")).isEqualTo(1.0);
        }

        @Test
        void 타임아웃이면_다시_부른다() {
            fail(timeout());
            respond(type("SCENARIO"));

            RouteStage.Result result = stage.run(DOCUMENT, SYSTEM, USER, MODEL, 1);

            assertThat(result.knowledgeType()).isEqualTo(KnowledgeType.SCENARIO);
            assertThat(llmClient.structuredPrompts).hasSize(2);
        }

        @Test
        void 타임아웃이_세_번이면_PROCESS로_폴백한다() {
            fail(timeout(), timeout(), timeout());

            RouteStage.Result result = stage.run(DOCUMENT, SYSTEM, USER, MODEL, 1);

            assertThat(result.knowledgeType()).isEqualTo(KnowledgeType.PROCESS);
            assertThat(result.fallback()).isTrue();
            assertThat(llmClient.structuredPrompts).hasSize(3);
            assertThat(fallbacks("timeout")).isEqualTo(1.0);
        }

        @Test
        void 그_밖의_예외는_재시도하지_않고_폴백한다() {
            fail(new IllegalStateException("400"));

            RouteStage.Result result = stage.run(DOCUMENT, SYSTEM, USER, MODEL, 1);

            assertThat(result.knowledgeType()).isEqualTo(KnowledgeType.PROCESS);
            assertThat(result.fallback()).isTrue();
            assertThat(llmClient.structuredPrompts).hasSize(1);
            assertThat(fallbacks("error")).isEqualTo(1.0);
        }

        @Test
        void 재시도_사이에_리미터_퍼밋을_반납한다() {
            // given — 퍼밋 1개: 재시도가 퍼밋을 쥔 채 다시 잡으려 하면 멈춘다
            RouteStage single = new RouteStage(llmClient, new LlmConcurrencyLimiter(1), meterRegistry);
            respond(type("X"), type("Y"), type("FACT"));

            RouteStage.Result result = assertTimeoutPreemptively(Duration.ofSeconds(2),
                    () -> single.run(DOCUMENT, SYSTEM, USER, MODEL, 1));

            assertThat(result.knowledgeType()).isEqualTo(KnowledgeType.FACT);
        }
    }

    @Nested
    class 컨텍스트_전파 {

        // LLM 클라이언트처럼 현재 컨텍스트에서 스팬을 여는 클라이언트 — 타임아웃용 별도 스레드에서 불려도 바깥 스팬의 자식이어야 한다
        class TracingClient extends FakeLlmClient {
            final Tracer tracer;

            TracingClient(Tracer tracer) {
                this.tracer = tracer;
            }

            @Override
            public String completeStructured(String modelId, String systemPrompt, String userPrompt, String schemaName,
                                             String schemaJson, int maxOutputTokens) {
                tracer.spanBuilder("chat route").startSpan().end();
                return super.completeStructured(modelId, systemPrompt, userPrompt, schemaName, schemaJson,
                        maxOutputTokens);
            }
        }

        @Test
        void 분류_호출_스팬은_호출자의_현재_스팬_아래에_붙는다() {
            // given — DEV-703: callWithTimeout 이 새 가상 스레드를 만들어도 OTel 컨텍스트가 따라가야 파일 트레이스에 묶인다
            InMemorySpanExporter exporter = InMemorySpanExporter.create();
            Tracer tracer = SdkTracerProvider.builder().addSpanProcessor(SimpleSpanProcessor.create(exporter)).build().get("test");
            TracingClient tracing = new TracingClient(tracer);
            tracing.structuredResponses.put(RouteStage.SCHEMA_NAME, new ArrayDeque<>(List.of(type("RULE"))));
            RouteStage traced = new RouteStage(tracing, new LlmConcurrencyLimiter(8), meterRegistry);
            Span file = tracer.spanBuilder("quiz_generation.file").startSpan();

            // when
            try (Scope ignored = file.makeCurrent()) {
                traced.run(DOCUMENT, SYSTEM, USER, MODEL, 1);
            }
            file.end();

            // then
            SpanData chat = exporter.getFinishedSpanItems().stream().filter(s -> s.getName().equals("chat route")).findFirst().orElseThrow();
            SpanData parent = exporter.getFinishedSpanItems().stream().filter(s -> s.getName().equals("quiz_generation.file")).findFirst().orElseThrow();
            assertThat(chat.getTraceId()).isEqualTo(parent.getTraceId());
            assertThat(chat.getParentSpanId()).isEqualTo(parent.getSpanId());
        }
    }

    @Nested
    class 호출_타임아웃 {

        // 정해진 횟수만큼은 응답 전에 오래 멈추는 클라이언트 — 멈춘 호출이 인터럽트됐는지 기록한다
        class SlowClient extends FakeLlmClient {
            final AtomicInteger slowCalls;
            final AtomicBoolean interrupted = new AtomicBoolean();

            SlowClient(int slowCalls) {
                this.slowCalls = new AtomicInteger(slowCalls);
            }

            @Override
            public String completeStructured(String modelId, String systemPrompt, String userPrompt, String schemaName,
                                             String schemaJson, int maxOutputTokens) {
                if (slowCalls.getAndDecrement() > 0) {
                    try {
                        Thread.sleep(5_000);
                    } catch (InterruptedException e) {
                        interrupted.set(true);
                        throw new IllegalStateException("interrupted");
                    }
                }
                return super.completeStructured(modelId, systemPrompt, userPrompt, schemaName, schemaJson,
                        maxOutputTokens);
            }
        }

        @Test
        void 호출이_제한_시간_안에_안_끝나면_타임아웃으로_보고_다시_부른다() {
            SlowClient slow = new SlowClient(1);
            slow.structuredResponses.put(RouteStage.SCHEMA_NAME, new ArrayDeque<>(List.of(type("RULE"))));
            RouteStage quick = new RouteStage(slow, new LlmConcurrencyLimiter(8), meterRegistry, Duration.ofMillis(100));

            RouteStage.Result result = assertTimeoutPreemptively(Duration.ofSeconds(2),
                    () -> quick.run(DOCUMENT, SYSTEM, USER, MODEL, 1));

            assertThat(result.knowledgeType()).isEqualTo(KnowledgeType.RULE);
            assertThat(result.calls()).hasSize(2);
        }

        @Test
        void 느린_호출이_세_번이면_오래_붙잡지_않고_PROCESS로_폴백한다() {
            SlowClient slow = new SlowClient(3);
            RouteStage quick = new RouteStage(slow, new LlmConcurrencyLimiter(8), meterRegistry, Duration.ofMillis(100));

            RouteStage.Result result = assertTimeoutPreemptively(Duration.ofSeconds(2),
                    () -> quick.run(DOCUMENT, SYSTEM, USER, MODEL, 1));

            assertThat(result.knowledgeType()).isEqualTo(KnowledgeType.PROCESS);
            assertThat(result.fallback()).isTrue();
            assertThat(fallbacks("timeout")).isEqualTo(1.0);
        }

        @Test
        void 제한_시간을_넘긴_호출은_인터럽트한다() throws Exception {
            SlowClient slow = new SlowClient(3);
            RouteStage quick = new RouteStage(slow, new LlmConcurrencyLimiter(8), meterRegistry, Duration.ofMillis(100));

            quick.run(DOCUMENT, SYSTEM, USER, MODEL, 1);

            for (int i = 0; i < 50 && !slow.interrupted.get(); i++) {
                Thread.sleep(20);
            }
            assertThat(slow.interrupted).isTrue();
        }
    }

    private static String type(String value) {
        return "{\"knowledgeType\":\"" + value + "\",\"reason\":\"R\"}";
    }

    private static RuntimeException timeout() {
        return new ResourceAccessException("read timed out", new SocketTimeoutException("Read timed out"));
    }

    private void respond(String... jsons) {
        llmClient.structuredResponses.put(RouteStage.SCHEMA_NAME, new ArrayDeque<>(List.of(jsons)));
    }

    private void fail(RuntimeException... errors) {
        llmClient.structuredErrors.put(RouteStage.SCHEMA_NAME, new ArrayDeque<>(List.of(errors)));
    }

    private double fallbacks(String reason) {
        var counter = meterRegistry.find(RouteStage.FALLBACK_METRIC).tag("reason", reason).counter();
        return counter == null ? 0 : counter.count();
    }
}
