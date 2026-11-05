package kr.moondeuk.api.review.generation.queue.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import org.junit.jupiter.api.Test;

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
        new GenerationQueueRegistrar(queue, prepare, transcribe, chunkInput, concept, generate, filter, progress)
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
}
