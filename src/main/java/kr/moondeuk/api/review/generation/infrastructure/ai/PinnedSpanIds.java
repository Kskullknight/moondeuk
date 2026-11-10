package kr.moondeuk.api.review.generation.infrastructure.ai;

import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanBuilder;
import io.opentelemetry.api.trace.SpanContext;
import io.opentelemetry.context.Context;
import io.opentelemetry.sdk.trace.IdGenerator;

/**
 * 지정한 스팬 하나를 정해 둔 trace id·span id 로 연다 (DEV-704).
 *
 * OTel SpanBuilder 에는 span id 를 지정하는 API 가 없다. 큐 파일 트레이스(QueueFileTrace)는 단계 스팬들이 결정론 id 의 합성 부모를
 * 가리키는데, 그 부모를 실제 스팬으로 export 하려면 같은 id 로 열어야 한다. 그래서 트레이서 프로바이더에 이 ID 생성기를 끼우고,
 * startRoot 가 스팬을 여는 동안만(같은 스레드·동기 호출) 정해 둔 id 를 돌려준다. 그 밖의 스팬은 기본 무작위 생성기를 쓴다.
 * 생성기가 끼워지지 않은 트레이서(noop 등)에서는 지정이 무시되고 평소처럼 열린다.
 * 단계 묶음 스팬처럼 부모 아래에 놓이는 스팬은 startChild 로 span id 만 정해 둔다 — trace id 는 SDK 가 부모 것을 물려준다.
 */
public final class PinnedSpanIds {

    private static final IdGenerator RANDOM = IdGenerator.random();
    private static final ThreadLocal<String[]> PINNED = new ThreadLocal<>();

    private static final IdGenerator GENERATOR = new IdGenerator() {
        @Override
        public String generateSpanId() {
            String[] pinned = PINNED.get();
            return pinned != null ? pinned[1] : RANDOM.generateSpanId();
        }

        @Override
        public String generateTraceId() {
            String[] pinned = PINNED.get();
            return pinned != null && pinned[0] != null ? pinned[0] : RANDOM.generateTraceId();
        }
    };

    private PinnedSpanIds() {
    }

    public static IdGenerator idGenerator() {
        return GENERATOR;
    }

    // 바깥 컨텍스트와 무관하게 부모 없는 루트로 연다 — 부모가 있으면 SDK 가 부모의 trace id 를 물려받아 지정이 깨진다
    public static Span startRoot(SpanBuilder builder, String traceId, String spanId) {
        PINNED.set(new String[] {traceId, spanId});
        try {
            return builder.setNoParent().startSpan();
        } finally {
            PINNED.remove();
        }
    }

    // 바깥 컨텍스트와 무관하게 지정한 부모 아래에 연다 — span id 만 정해 두고 trace id 는 부모 것을 따른다
    public static Span startChild(SpanBuilder builder, SpanContext parent, String spanId) {
        PINNED.set(new String[] {null, spanId});
        try {
            return builder.setParent(Context.root().with(Span.wrap(parent))).startSpan();
        } finally {
            PINNED.remove();
        }
    }
}
