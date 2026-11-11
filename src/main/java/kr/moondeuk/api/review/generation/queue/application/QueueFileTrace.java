package kr.moondeuk.api.review.generation.queue.application;

import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanBuilder;
import io.opentelemetry.api.trace.SpanContext;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.api.trace.TraceFlags;
import io.opentelemetry.api.trace.TraceState;
import io.opentelemetry.api.trace.Tracer;
import io.opentelemetry.context.Context;
import io.opentelemetry.context.Scope;
import kr.moondeuk.api.content.repository.ContentRepository;
import kr.moondeuk.api.review.generation.infrastructure.ai.LlmFileTrace;
import kr.moondeuk.api.review.generation.infrastructure.ai.PinnedSpanIds;
import kr.moondeuk.api.review.generation.repository.QuizGenerationJobRepository;
import kr.moondeuk.api.shared.infrastructure.queue.TaskEnvelope;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.Collections;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Supplier;

/**
 * 큐 파이프라인(DEV-694)에서 파일 하나의 메시지들을 Langfuse 트레이스 하나로 묶는다 (DEV-703) — LlmFileTrace(DEV-583)의 큐 버전.
 *
 * 기존 경로는 파일 처리가 한 스레드 안이라 루트 스팬을 current 로 두면 됐지만, 큐 경로는 단계마다 다른 메시지·가상 스레드(블루/그린 중엔
 * 다른 태스크)에서 돌아 전파할 컨텍스트가 없다. 그래서 trace id 를 (jobId, fileId) 에서 결정론적으로 만들어 합성 원격 부모로 삼고,
 * 메시지마다 단계 스팬 queue.<큐 이름> 을 그 아래에 연다. 그 안의 LLM 스팬(현재 컨텍스트를 부모로 삼음)과 virtualTaskExecutor 팬아웃
 * (mdcTaskDecorator 가 OTel 컨텍스트 전파)이 자식으로 붙고, Langfuse 는 같은 trace id 의 observation 을 한 트레이스로 모은다.
 * 트레이스 속성(langfuse.trace.* / session / user)은 단계 스팬마다 싣는다 — 어느 단계 메시지가 먼저 도착하든 트레이스에 반영되도록.
 * 메시지 포맷은 바꾸지 않는다(재전달·DLQ 호환).
 *
 * 합성 부모는 파일의 첫 단계(prepare-file) 메시지를 받자마자, 작업 전에 같은 id 의 루트 스팬 quiz_generation.file 로 열고 바로 닫아
 * export 한다(DEV-704) — 그래야 Langfuse 에서 단계 스팬들이 평평하지 않고 루트 아래에 놓인다. 파일 완료 때 내면 중간에 죽은 파일은
 * 루트가 영영 없으므로 시작에 낸다(루트 막대가 짧은 대신 파일 전체 시간은 트레이스 latency 로 본다). 재전달마다 다시 내도 같은 id 다.
 * 루트에는 파일의 LLM 입력 토큰 수도 싣는다(DEV-710) — 파일 조회가 필요한 값이라 메시지마다가 아니라 이때 한 번만 읽는다.
 *
 * 루트와 메시지 스팬 사이에는 단계 묶음 스팬 stage.<단계> 를 둔다(DEV-704) — 전사 창 수십 개·개념·생성이 한 줄로 섞이지 않고 단계끼리
 * 모이게. span id 를 (jobId, fileId, 단계) 에서 결정론적으로 만들어, 메시지마다 같은 id 로 열고 바로 닫아 export 하고 그 아래에
 * 메시지 스팬을 연다. 실제로 돈 단계만 묶음이 생기고, 어느 메시지든 자기 묶음을 스스로 내므로 prepare-file 메시지에 기대지 않는다.
 * 묶음 막대가 단계 전체 시간을 보이도록, 시작 시각은 이 프로세스가 그 단계의 첫 메시지를 받은 때로 고정하고(stageStarts) 메시지가
 * 시작할 때와 끝날 때 한 번씩 "시작 ~ 지금" 으로 다시 낸다. 같은 id 가 여러 번 나가며 Langfuse 가 observation id 로 하나로 합치는데,
 * 나중에 나간 것일수록 끝이 늦으므로 마지막 것이 남으면 막대는 첫 메시지 시작 ~ 마지막 메시지 종료가 된다. 시작 시각은 프로세스
 * 메모리에만 있어, 재기동하거나 블루/그린 중 다른 태스크가 같은 단계를 이어받으면 그 태스크가 받은 첫 메시지부터로 짧아질 수 있다.
 */
@Component
public class QueueFileTrace {

    static final String SPAN_PREFIX = "queue.";
    static final String STAGE_PREFIX = "stage.";
    private static final String DLQ_SUFFIX = "-dlq";
    static final String TRACE_NAME = "quiz-generation/STAGED";
    static final String ROOT_SPAN_NAME = LlmFileTrace.SPAN_NAME;
    private static final String TRACE_METADATA = "langfuse.trace.metadata.";
    private static final String OBSERVATION_METADATA = "langfuse.observation.metadata.";
    private static final HexFormat HEX = HexFormat.of();

    private static final int STAGE_STARTS_CAPACITY = 10_000;

    // (트레이스, 단계 묶음) → 이 프로세스가 그 단계의 첫 메시지를 받은 시각. 끝난 파일을 알 수 없어 최근에 쓴 것만 남긴다(LRU)
    private final Map<String, Instant> stageStarts = Collections.synchronizedMap(
            new LinkedHashMap<>(256, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, Instant> eldest) {
                    return size() > STAGE_STARTS_CAPACITY;
                }
            });

    private final Tracer tracer;
    private final QuizGenerationJobRepository jobs;
    private final ContentRepository contents;

    public QueueFileTrace(Tracer tracer, QuizGenerationJobRepository jobs, ContentRepository contents) {
        this.tracer = tracer;
        this.jobs = jobs;
        this.contents = contents;
    }

    public void inFileTrace(String queue, TaskEnvelope envelope, Runnable work) {
        inFileTrace(queue, envelope, () -> {
            work.run();
            return null;
        });
    }

    public <T> T inFileTrace(String queue, TaskEnvelope envelope, Supplier<T> work) {
        QueueMessage message = QueueMessage.fromJson(envelope.body());
        String traceId = traceId(message.jobId(), message.fileId());
        String rootSpanId = parentSpanId(message.jobId(), message.fileId());
        String memberId = jobs.findById(message.jobId()).map(job -> job.getMemberId()).orElse(null);
        if (GenerationQueues.PREPARE_FILE.equals(queue)) {
            exportRoot(message, memberId, traceId, rootSpanId);
        }
        String stage = stageOf(queue);
        String stageSpanId = stageSpanId(message.jobId(), message.fileId(), stage);
        exportStage(stage, message, memberId, traceId, rootSpanId, stageSpanId);
        SpanContext parent = SpanContext.createFromRemoteParent(traceId, stageSpanId, TraceFlags.getSampled(),
                TraceState.getDefault());
        // 바깥 컨텍스트(폴러·실행기 스팬)와 무관하게 항상 파일 트레이스의 단계 묶음 아래에 둔다
        Span span = tracer.spanBuilder(SPAN_PREFIX + queue)
                .setParent(Context.root().with(Span.wrap(parent)))
                .startSpan();
        tagTrace(span, message, memberId);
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
            // 이 메시지의 끝까지로 묶음을 늘려 다시 낸다 — 성공·실패와 무관하게
            exportStage(stage, message, memberId, traceId, rootSpanId, stageSpanId);
        }
    }

    // 루트는 막대가 아니라 계층을 위한 것이라 열자마자 닫는다 — 작업이 실패하거나 프로세스가 중간에 죽어도 이미 나가 있다
    private void exportRoot(QueueMessage message, String memberId, String traceId, String rootSpanId) {
        SpanBuilder builder = tracer.spanBuilder(ROOT_SPAN_NAME);
        Span root = PinnedSpanIds.startRoot(builder, traceId, rootSpanId);
        tagTrace(root, message, memberId);
        tagLlmInputTokens(root, message.fileId());
        root.end();
    }

    // 파일에 저장된 LLM 입력 토큰 수(업로드 때 측정) — 기존 경로의 LlmFileTrace.tagLlmInputTokens 와 같은 키다(DEV-710).
    // 트레이스 메타데이터는 어느 스팬에 실어도 트레이스에 합쳐지므로, 메시지마다 파일을 읽지 않고 루트를 낼 때 한 번만 읽는다.
    // 측정 전이거나 내용이 바뀌어 비었으면 남기지 않는다
    private void tagLlmInputTokens(Span root, String fileId) {
        if (fileId == null) {
            return;
        }
        contents.findById(fileId)
                .map(content -> content.getLlmInputTokens())
                .ifPresent(tokens -> root.setAttribute(TRACE_METADATA + "llm_input_tokens", tokens.longValue()));
    }

    // 단계의 첫 메시지 시각 ~ 지금 으로 열고 바로 닫는다 — 작업 전에도 내므로 프로세스가 중간에 죽어도 묶음은 이미 나가 있다
    private void exportStage(String stage, QueueMessage message, String memberId, String traceId, String rootSpanId,
                             String stageSpanId) {
        SpanContext root = SpanContext.createFromRemoteParent(traceId, rootSpanId, TraceFlags.getSampled(),
                TraceState.getDefault());
        Instant start = stageStarts.computeIfAbsent(traceId + ":" + stageSpanId, key -> Instant.now());
        Span group = PinnedSpanIds.startChild(tracer.spanBuilder(STAGE_PREFIX + stage).setStartTimestamp(start), root,
                stageSpanId);
        tagTrace(group, message, memberId);
        group.end(Instant.now());
    }

    // 소비자가 있는 DLQ(transcribe-window-dlq)는 원래 단계의 일이라 그 묶음에 넣는다
    private static String stageOf(String queue) {
        return queue.endsWith(DLQ_SUFFIX) ? queue.substring(0, queue.length() - DLQ_SUFFIX.length()) : queue;
    }

    private static void tagTrace(Span span, QueueMessage message, String memberId) {
        span.setAttribute("langfuse.trace.name", TRACE_NAME);
        span.setAttribute("langfuse.session.id", message.jobId());
        if (message.fileId() != null) {
            span.setAttribute(TRACE_METADATA + "file_id", message.fileId());
        }
        if (memberId != null) {
            span.setAttribute("langfuse.user.id", memberId);
        }
    }

    // SHA-256(jobId ":" fileId) 앞 16바이트 — 같은 파일을 다른 잡에서 다시 생성해도 트레이스가 섞이지 않게 잡을 섞는다
    static String traceId(String jobId, String fileId) {
        return HEX.formatHex(digest(jobId, fileId), 0, 16);
    }

    // 그다음 8바이트 — 합성 부모이자 prepare-file 때 export 하는 루트 스팬의 span id
    static String parentSpanId(String jobId, String fileId) {
        return HEX.formatHex(digest(jobId, fileId), 16, 24);
    }

    // SHA-256(jobId ":" fileId ":" 단계) 앞 8바이트 — 단계 묶음 스팬의 span id. 같은 파일·같은 단계의 메시지는 어디서 돌든 같은 값
    static String stageSpanId(String jobId, String fileId, String stage) {
        return HEX.formatHex(digest(jobId, fileId + ":" + stage), 0, 8);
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
