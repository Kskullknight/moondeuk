package kr.moondeuk.api.review.generation.infrastructure.ai;

import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.api.trace.Tracer;
import io.opentelemetry.context.Context;
import io.opentelemetry.context.ContextKey;
import io.opentelemetry.context.Scope;
import org.springframework.stereotype.Component;

import java.util.function.Supplier;

/**
 * 퀴즈 생성 파일 하나를 LLM 트레이스 하나로 묶는다 (DEV-583).
 *
 * LLM 클라이언트는 호출마다 스팬을 열기만 하므로, 부모가 없으면 개념 추출·요약·문제 생성이 각자 트레이스가 된다.
 * 파일 처리 전체를 루트 스팬으로 감싸 현재 컨텍스트로 두면, 그 안(가상 스레드 팬아웃 포함 — mdcTaskDecorator가
 * OTel 컨텍스트를 전파)의 LLM 스팬이 자식으로 붙고 Langfuse가 자식 비용을 트레이스 합계로 보여준다.
 * 트레이스 속성은 Langfuse 전용 키(langfuse.*)다 — LangSmith provider에서는 부모-자식 구조만 생기고 속성은 무시된다.
 */
@Component
public class LlmFileTrace {

    public static final String SPAN_NAME = "quiz_generation.file";
    private static final String TRACE_NAME = "quiz-generation";
    private static final String TRACE_METADATA = "langfuse.trace.metadata.";

    // 파일 스팬 — 현재 스팬이 다른 스팬이어도 태깅 대상을 정확히 찾는다
    private static final ContextKey<Span> FILE_SPAN = ContextKey.named("llm-file-span");

    private final Tracer tracer;

    public LlmFileTrace(Tracer tracer) {
        this.tracer = tracer;
    }

    // 파일 하나의 처리를 새 트레이스의 루트 스팬 안에서 실행한다 — 바깥 컨텍스트와 무관하게 항상 루트다.
    public <T> T inFileTrace(String jobId, String memberId, String fileId, Supplier<T> work) {
        Span span = tracer.spanBuilder(SPAN_NAME).setNoParent().startSpan();
        span.setAttribute("langfuse.trace.name", TRACE_NAME);
        span.setAttribute("langfuse.session.id", jobId);
        span.setAttribute("langfuse.user.id", memberId);
        span.setAttribute(TRACE_METADATA + "file_id", fileId);
        try (Scope ignored = Context.current().with(span).with(FILE_SPAN, span).makeCurrent()) {
            return work.get();
        } catch (RuntimeException e) {
            span.recordException(e);
            span.setStatus(StatusCode.ERROR);
            throw e;
        } finally {
            span.end();
        }
    }

    // 라우터가 경로를 정한 뒤 호출 — 트레이스 이름에 경로를 붙여 Langfuse에서 경로별로 거를 수 있게 한다
    public void tagRoute(String route, String fileType) {
        Span span = currentFileSpan();
        span.setAttribute("langfuse.trace.name", TRACE_NAME + "/" + route);
        span.setAttribute(TRACE_METADATA + "route", route);
        span.setAttribute(TRACE_METADATA + "file_type", fileType);
    }

    // 파일에 저장된 LLM 입력 토큰 수(생성 요청 때 측정) — 트레이스를 문서 크기로 거르고 정렬한다. 측정 전이거나 내용이 바뀌어 비었으면 남기지 않는다
    public void tagLlmInputTokens(Integer llmInputTokens) {
        if (llmInputTokens == null) {
            return;
        }
        currentFileSpan().setAttribute(TRACE_METADATA + "llm_input_tokens", llmInputTokens.longValue());
    }

    // 파일 실패 정책이 예외를 삼켜도 트레이스에는 실패와 실패 코드가 남도록 한다
    public void tagFailure(String failureCode) {
        Span span = currentFileSpan();
        span.setStatus(StatusCode.ERROR, failureCode);
        span.setAttribute(TRACE_METADATA + "failure_code", failureCode);
    }

    private static Span currentFileSpan() {
        Span span = Context.current().get(FILE_SPAN);
        return span != null ? span : Span.getInvalid();
    }
}
