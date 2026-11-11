package kr.moondeuk.api.review.generation.queue.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doThrow;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import org.junit.jupiter.api.Test;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;

import java.util.concurrent.atomic.AtomicReference;

import kr.moondeuk.api.content.repository.ContentRepository;
import kr.moondeuk.api.review.generation.repository.QuizGenerationJobRepository;
import kr.moondeuk.api.shared.infrastructure.queue.InMemoryTaskQueue;
import kr.moondeuk.api.shared.infrastructure.queue.TaskEnvelope;
import kr.moondeuk.api.shared.infrastructure.queue.UnsupportedTaskException;

// 큐 등록(DEV-694) — 워커 핸들러를 큐 이름에 등록하고, 메시지 하나를 처리할 때마다 그 잡의 진행률을 다시 계산한다.
// 메시지마다 파일 트레이스 단계 스팬(QueueFileTrace, DEV-703)으로 감싼다.
class GenerationQueueRegistrarTest {

    private static QueueFileTrace noopFileTrace() {
        return new QueueFileTrace(OpenTelemetry.noop().getTracer("test"), mock(QuizGenerationJobRepository.class),
                mock(ContentRepository.class));
    }

    @Test
    void 큐마다_워커를_등록하고_처리_뒤_잡_진행률을_올린다() {
        // given
        InMemoryTaskQueue queue = InMemoryTaskQueue.manual();
        PrepareFileWorker prepare = mock(PrepareFileWorker.class);
        TranscribeWindowWorker transcribe = mock(TranscribeWindowWorker.class);
        ChunkInputWorker chunkInput = mock(ChunkInputWorker.class);
        ConceptWorker concept = mock(ConceptWorker.class);
        GenerateWorker generate = mock(GenerateWorker.class);
        FilterWorker filter = mock(FilterWorker.class);
        QueueProgress progress = mock(QueueProgress.class);
        new GenerationQueueRegistrar(queue, prepare, transcribe, chunkInput, concept, generate, filter, progress,
                new QueueMetrics(new SimpleMeterRegistry()), noopFileTrace())
                .register();
        String body = new QueueMessage("job-1", "file-1", "u-1").toJson();
        for (String name : new String[] {GenerationQueues.PREPARE_FILE, GenerationQueues.TRANSCRIBE_WINDOW,
                GenerationQueues.TRANSCRIBE_WINDOW_DLQ, GenerationQueues.CHUNK_INPUT, GenerationQueues.CONCEPT,
                GenerationQueues.GENERATE, GenerationQueues.FILTER}) {
            queue.publish(name, body);
        }

        // when
        int handled = 0;
        for (String name : new String[] {GenerationQueues.PREPARE_FILE, GenerationQueues.TRANSCRIBE_WINDOW,
                GenerationQueues.TRANSCRIBE_WINDOW_DLQ, GenerationQueues.CHUNK_INPUT, GenerationQueues.CONCEPT,
                GenerationQueues.GENERATE, GenerationQueues.FILTER}) {
            handled += queue.drain(name);
        }

        // then
        assertThat(handled).isEqualTo(7);
        verify(prepare).handle(any(TaskEnvelope.class));
        verify(transcribe).handle(any(TaskEnvelope.class));
        verify(transcribe).handleDeadLetter(any(TaskEnvelope.class));
        verify(chunkInput).handle(any(TaskEnvelope.class));
        verify(concept).handle(any(TaskEnvelope.class));
        verify(generate).handle(any(TaskEnvelope.class));
        verify(filter).handle(any(TaskEnvelope.class));
        verify(progress, org.mockito.Mockito.times(7)).report("job-1");
    }

    @Test
    void 메시지_처리를_큐별로_재고_핸들러가_던져도_진행률을_올리고_예외를_넘긴다() {
        // given
        InMemoryTaskQueue queue = InMemoryTaskQueue.manual();
        ConceptWorker concept = mock(ConceptWorker.class);
        doThrow(new IllegalStateException("일시 오류")).doNothing().when(concept).handle(any(TaskEnvelope.class));
        QueueProgress progress = mock(QueueProgress.class);
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        new GenerationQueueRegistrar(queue, mock(PrepareFileWorker.class), mock(TranscribeWindowWorker.class),
                mock(ChunkInputWorker.class), concept, mock(GenerateWorker.class), mock(FilterWorker.class), progress,
                new QueueMetrics(registry), noopFileTrace()).register();
        queue.publish(GenerationQueues.CONCEPT, new QueueMessage("job-1", "file-1", "c-1").toJson());

        // when & then
        assertThatThrownBy(() -> queue.deliverNext(GenerationQueues.CONCEPT)).hasMessage("일시 오류");
        assertThat(registry.get("quiz.generation.queue.handle").tags("queue", GenerationQueues.CONCEPT, "outcome", "error")
                .timer().count()).isEqualTo(1);
        verify(progress).report("job-1");

        queue.drain(GenerationQueues.CONCEPT);
        assertThat(registry.get("quiz.generation.queue.redelivered").tag("queue", GenerationQueues.CONCEPT)
                .counter().count()).isEqualTo(1);
    }

    @Test
    void 워커는_그_큐_이름의_파일_트레이스_단계_스팬_안에서_불린다() {
        // given — DEV-703: 워커가 LLM 스팬을 열면 같은 파일의 다른 단계와 한 트레이스로 모여야 한다
        InMemorySpanExporter exporter = InMemorySpanExporter.create();
        QueueFileTrace fileTrace = new QueueFileTrace(
                SdkTracerProvider.builder().addSpanProcessor(SimpleSpanProcessor.create(exporter)).build().get("test"),
                mock(QuizGenerationJobRepository.class), mock(ContentRepository.class));
        InMemoryTaskQueue queue = InMemoryTaskQueue.manual();
        GenerateWorker generate = mock(GenerateWorker.class);
        AtomicReference<String> traceIdSeenByWorker = new AtomicReference<>();
        org.mockito.Mockito.doAnswer(invocation -> {
            traceIdSeenByWorker.set(Span.current().getSpanContext().getTraceId());
            return null;
        }).when(generate).handle(any(TaskEnvelope.class));
        new GenerationQueueRegistrar(queue, mock(PrepareFileWorker.class), mock(TranscribeWindowWorker.class),
                mock(ChunkInputWorker.class), mock(ConceptWorker.class), generate, mock(FilterWorker.class),
                mock(QueueProgress.class), new QueueMetrics(new SimpleMeterRegistry()), fileTrace).register();
        queue.publish(GenerationQueues.GENERATE, new QueueMessage("job-1", "file-1", "b-1").toJson());

        // when
        queue.drain(GenerationQueues.GENERATE);

        // then
        String expectedTraceId = QueueFileTrace.traceId("job-1", "file-1");
        assertThat(traceIdSeenByWorker.get()).isEqualTo(expectedTraceId);
        // 단계 묶음 스팬(stage.generate, DEV-704 — 메시지 시작·종료 때 한 번씩)과 그 아래 메시지 스팬 — 모두 같은 파일 트레이스
        assertThat(exporter.getFinishedSpanItems())
                .allSatisfy(span -> assertThat(span.getTraceId()).isEqualTo(expectedTraceId))
                .extracting(span -> span.getName())
                .containsExactly("stage." + GenerationQueues.GENERATE, "queue." + GenerationQueues.GENERATE,
                        "stage." + GenerationQueues.GENERATE);
    }

    @Test
    void 모르는_버전의_메시지는_워커를_부르지_않고_처리할_수_없다고_던진다() {
        // given — DEV-705: 구 태스크가 신 태스크의 메시지를 받으면 ACK 하지 않고 돌려놓아 신 태스크가 받게
        InMemoryTaskQueue queue = InMemoryTaskQueue.manual();
        ConceptWorker concept = mock(ConceptWorker.class);
        QueueProgress progress = mock(QueueProgress.class);
        new GenerationQueueRegistrar(queue, mock(PrepareFileWorker.class), mock(TranscribeWindowWorker.class),
                mock(ChunkInputWorker.class), concept, mock(GenerateWorker.class), mock(FilterWorker.class), progress,
                new QueueMetrics(new SimpleMeterRegistry()), noopFileTrace()).register();
        queue.publish(GenerationQueues.CONCEPT, "{\"jobId\":\"job-1\",\"fileId\":\"file-1\",\"unitId\":\"c-1\",\"version\":"
                + (QueueMessage.VERSION + 1) + "}");

        // when & then
        assertThatThrownBy(() -> queue.deliverNext(GenerationQueues.CONCEPT))
                .isInstanceOf(UnsupportedTaskException.class)
                .hasMessageContaining("version");
        verify(concept, never()).handle(any(TaskEnvelope.class));
        verify(progress, never()).report(any());
    }

    @Test
    void 읽을_수_없는_메시지는_원래_예외를_그대로_던지고_진행률은_건드리지_않는다() {
        // given — 이전엔 finally 의 재파싱이 같은 예외를 다시 던져 원인을 가렸다
        InMemoryTaskQueue queue = InMemoryTaskQueue.manual();
        QueueProgress progress = mock(QueueProgress.class);
        new GenerationQueueRegistrar(queue, mock(PrepareFileWorker.class), mock(TranscribeWindowWorker.class),
                mock(ChunkInputWorker.class), mock(ConceptWorker.class), mock(GenerateWorker.class), mock(FilterWorker.class),
                progress, new QueueMetrics(new SimpleMeterRegistry()), noopFileTrace()).register();
        queue.publish(GenerationQueues.CONCEPT, "{not json");

        // when & then
        assertThatThrownBy(() -> queue.deliverNext(GenerationQueues.CONCEPT))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("큐 메시지를 읽을 수 없음");
        verify(progress, never()).report(any());
    }
}
