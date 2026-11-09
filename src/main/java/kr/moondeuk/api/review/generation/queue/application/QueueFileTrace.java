package kr.moondeuk.api.review.generation.queue.application;

import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanContext;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.api.trace.TraceFlags;
import io.opentelemetry.api.trace.TraceState;
import io.opentelemetry.api.trace.Tracer;
import io.opentelemetry.context.Context;
import io.opentelemetry.context.Scope;
import kr.moondeuk.api.review.generation.repository.QuizGenerationJobRepository;
import kr.moondeuk.api.shared.infrastructure.queue.TaskEnvelope;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.function.Supplier;

/**
 * 큐 파이프라인(DEV-694)에서 파일 하나의 메시지들을 Langfuse 트레이스 하나로 묶는다 (DEV-703) — LlmFileTrace(DEV-583)의 큐 버전.
 *
 * 기존 경로는 파일 처리가 한 스레드 안이라 루트 스팬을 current 로 두면 됐지만, 큐 경로는 단계마다 다른 메시지·가상 스레드(블루/그린 중엔
 * 다른 태스크)에서 돌아 전파할 컨텍스트가 없다. 그래서 trace id 를 (jobId, fileId) 에서 결정론적으로 만들어 합성 원격 부모로 삼고,
 * 메시지마다 단계 스팬 queue.<큐 이름> 을 그 아래에 연다. 그 안의 LLM 스팬(현재 컨텍스트를 부모로 삼음)과 virtualTaskExecutor 팬아웃
 * (mdcTaskDecorator 가 OTel 컨텍스트 전파)이 자식으로 붙고, Langfuse 는 같은 trace id 의 observation 을 한 트레이스로 모은다.
 * 합성 부모 스팬 자체는 export 되지 않으므로 트레이스 속성(langfuse.trace.* / session / user)은 단계 스팬마다 싣는다 —
 * 어느 단계 메시지가 먼저 도착하든 트레이스에 반영되도록. 메시지 포맷은 바꾸지 않는다(재전달·DLQ 호환).
 */
@Component
public class QueueFileTrace {

    static final String SPAN_PREFIX = "queue.";
    static final String TRACE_NAME = "quiz-generation/STAGED";
    private static final String TRACE_METADATA = "langfuse.trace.metadata.";
    private static final String OBSERVATION_METADATA = "langfuse.observation.metadata.";
    private static final HexFormat HEX = HexFormat.of();

    private final Tracer tracer;
    private final QuizGenerationJobRepository jobs;

    public QueueFileTrace(Tracer tracer, QuizGenerationJobRepository jobs) {
        this.tracer = tracer;
        this.jobs = jobs;
    }

    public void inFileTrace(String queue, TaskEnvelope envelope, Runnable work) {
        inFileTrace(queue, envelope, () -> {
            work.run();
            return null;
        });
    }

    public <T> T inFileTrace(String queue, TaskEnvelope envelope, Supplier<T> work) {
        QueueMessage message = QueueMessage.fromJson(envelope.body());
        SpanContext parent = SpanContext.createFromRemoteParent(traceId(message.jobId(), message.fileId()),
                parentSpanId(message.jobId(), message.fileId()), TraceFlags.getSampled(), TraceState.getDefault());
        // 바깥 컨텍스트(폴러·실행기 스팬)와 무관하게 항상 파일 트레이스 아래에 둔다
        Span span = tracer.spanBuilder(SPAN_PREFIX + queue)
                .setParent(Context.root().with(Span.wrap(parent)))
                .startSpan();
        span.setAttribute("langfuse.trace.name", TRACE_NAME);
        span.setAttribute("langfuse.session.id", message.jobId());
        if (message.fileId() != null) {
            span.setAttribute(TRACE_METADATA + "file_id", message.fileId());
        }
        jobs.findById(message.jobId()).ifPresent(job -> span.setAttribute("langfuse.user.id", job.getMemberId()));
        span.setAttribute(OBSERVATION_METADATA + "queue", queue);
        if (message.unitId() != null) {
            span.setAttribute(OBSERVATION_METADATA + "unit_id", message.unitId());
        }
        span.setAttribute(OBSERVATION_METADATA + "receive_count", envelope.receiveCount());
        try (Scope ignored = span.makeCurrent()) {
            return work.get();
        } catch (RuntimeException e) {
            span.recordException(e);
            span.setStatus(StatusCode.ERROR);
            throw e;
        } finally {
            span.end();
        }
    }

    // SHA-256(jobId ":" fileId) 앞 16바이트 — 같은 파일을 다른 잡에서 다시 생성해도 트레이스가 섞이지 않게 잡을 섞는다
    static String traceId(String jobId, String fileId) {
        return HEX.formatHex(digest(jobId, fileId), 0, 16);
    }

    // 그다음 8바이트 — 합성 부모의 span id. export 되지 않는 자리표시라 값만 결정론적이면 된다
    static String parentSpanId(String jobId, String fileId) {
        return HEX.formatHex(digest(jobId, fileId), 16, 24);
    }

    private static byte[] digest(String jobId, String fileId) {
        try {
            MessageDigest sha = MessageDigest.getInstance("SHA-256");
            return sha.digest((jobId + ":" + (fileId == null ? "" : fileId)).getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 을 쓸 수 없습니다", e);
        }
    }
}
