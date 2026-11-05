package kr.moondeuk.api.review.generation.queue.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doThrow;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import org.junit.jupiter.api.Test;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

import kr.moondeuk.api.shared.infrastructure.queue.InMemoryTaskQueue;
import kr.moondeuk.api.shared.infrastructure.queue.TaskEnvelope;

// 큐 등록(DEV-694) — 워커 핸들러를 큐 이름에 등록하고, 메시지 하나를 처리할 때마다 그 잡의 진행률을 다시 계산한다.
class GenerationQueueRegistrarTest {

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
                new QueueMetrics(new SimpleMeterRegistry()))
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
                new QueueMetrics(registry)).register();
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
}
