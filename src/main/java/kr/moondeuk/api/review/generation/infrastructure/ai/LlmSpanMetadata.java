package kr.moondeuk.api.review.generation.infrastructure.ai;

import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.trace.Span;
import kr.moondeuk.api.review.workbench.application.WorkbenchTraceContext;

import java.util.List;
import java.util.Map;

/**
 * LLM 스팬 메타데이터의 provider별 네임스페이스 seam (DEV-457).
 *
 * 관측 플랫폼마다 최상위 메타데이터로 인식하는 속성 접두사가 다르다 —
 * LangSmith는 langsmith.metadata.*, Langfuse는 langfuse.observation.metadata.* 만
 * 매핑하고 그 외는 catch-all로 밀려난다. 계측 코드는 논리 키만 알고,
 * 접두사와 provider 전용 기본 태그(예: LangSmith 비용 매칭용 ls_provider)는
 * 활성 트레이싱 구성이 주입한다.
 */
public class LlmSpanMetadata {

    private final String prefix;
    private final Map<String, String> defaultTags;

    public LlmSpanMetadata(String prefix, Map<String, String> defaultTags) {
        this.prefix = prefix;
        this.defaultTags = Map.copyOf(defaultTags);
    }

    public void tag(Span span, String key, String value) {
        span.setAttribute(prefix + key, value);
    }

    public void tag(Span span, String key, long value) {
        span.setAttribute(prefix + key, value);
    }

    public void tagDoubles(Span span, String key, List<Double> values) {
        span.setAttribute(AttributeKey.doubleArrayKey(prefix + key), values);
    }

    public void tagBooleans(Span span, String key, List<Boolean> values) {
        span.setAttribute(AttributeKey.booleanArrayKey(prefix + key), values);
    }

    // 스팬 시작 시 한 번 호출 — provider 전용 고정 태그 일괄 기록
    public void tagDefaults(Span span) {
        defaultTags.forEach((key, value) -> span.setAttribute(prefix + key, value));
    }

    // 워크벤치 실행 중이면 스팬에 run·파이프라인을 남긴다 — 관측 플랫폼에서 실행별 비용을 골라내는 키 (DEV-442). 벤더 공용.
    public void tagWorkbench(Span span) {
        String runId = WorkbenchTraceContext.runId();
        if (runId != null) {
            tag(span, WorkbenchTraceContext.RUN_ID, runId);
            String pipeline = WorkbenchTraceContext.pipeline();
            if (pipeline != null) {
                tag(span, WorkbenchTraceContext.PIPELINE, pipeline);
            }
        }
    }
}
