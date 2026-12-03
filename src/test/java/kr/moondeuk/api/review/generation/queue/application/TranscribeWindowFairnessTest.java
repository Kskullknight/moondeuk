package kr.moondeuk.api.review.generation.queue.application;

import kr.moondeuk.api.review.generation.queue.repository.FairReleaseRepository;
import kr.moondeuk.api.review.generation.queue.repository.FairReleaseRepository.Stage;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.PlatformTransactionManager;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import kr.moondeuk.api.review.generation.application.staged.TranscribeStage;
import kr.moondeuk.api.review.generation.domain.QuizGenerationJob;
import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.pdf.PdfSliceArtifact;
import kr.moondeuk.api.review.generation.queue.domain.GenerationChunking;
import kr.moondeuk.api.review.generation.queue.domain.GenerationWindow;
import kr.moondeuk.api.review.generation.queue.repository.GenerationChunkingRepository;
import kr.moondeuk.api.review.generation.queue.repository.GenerationWindowRepository;
import kr.moondeuk.api.review.generation.repository.QuizGenerationJobRepository;
import kr.moondeuk.api.shared.infrastructure.queue.InMemoryTaskQueue;
import kr.moondeuk.api.shared.infrastructure.queue.QueueProperties;
import kr.moondeuk.api.support.AbstractPersistenceTest;

// 전사 창 번갈아 내보내기 — 큰 문서(창 5개)가 먼저 들어온 뒤 작은 문서(창 2개)가 들어왔을 때 워커 하나가 꺼내는 순서.
// 큐에 퀴즈 생성 작업마다 창 하나만 서 있으면 번갈아 처리되고, 전부 세우면(예전 방식) 큰 문서가 끝날 때까지 작은 문서가 기다린다.
class TranscribeWindowFairnessTest extends AbstractPersistenceTest {

    @Autowired
    FairReleaseRepository fairRelease;

    @Autowired
    GenerationChunkingRepository chunkings;

    @Autowired
    GenerationWindowRepository windows;

    @Autowired
    PlatformTransactionManager transactionManager;

    final TranscribeStage transcribeStage = mock(TranscribeStage.class);
    final QuizGenerationJobRepository jobRepository = mock(QuizGenerationJobRepository.class);
    final InMemoryTaskQueue queue = InMemoryTaskQueue.manual();
    final List<String> transcribed = new ArrayList<>();

    @BeforeEach
    void setUp() {
        when(jobRepository.findById(any())).thenAnswer(invocation -> Optional.of(runningJob()));
        when(transcribeStage.transcribeWindow(any(), any(), any())).thenAnswer(invocation -> {
            transcribed.add(invocation.<PdfSliceArtifact>getArgument(0).s3Key());
            return new TranscribeStage.WindowTranscript("본문", 10L);
        });
        chunkings.insert(GenerationChunking.preparing("c-big", "job-big", "file-big"));
        chunkings.startWindows("c-big", 5, GenerationChunking.Status.TRANSCRIBING);
        chunkings.insert(GenerationChunking.preparing("c-small", "job-small", "file-small"));
        chunkings.startWindows("c-small", 2, GenerationChunking.Status.TRANSCRIBING);
    }

    private static QuizGenerationJob runningJob() {
        QuizGenerationJob job = QuizGenerationJob.start("member-1", "1주차",
                List.of(new QuizGenerationJob.JobFile("file-1", "a.pdf", 1)));
        job.useQueuePipeline();
        job.run();
        return job;
    }

    // 큰 문서의 창을 전부 자른 뒤 작은 문서의 창을 자른다 — 파일 준비 워커가 창마다 내보내기 규칙을 부르는 것과 같다
    private void arrive(int inLine) {
        FairReleaser releaser = QueueTestSupport.releaser(fairRelease, queue, inLine);
        QueueProperties properties = new QueueProperties(QueueProperties.Transport.MEMORY, 20, Map.of(
                GenerationQueues.TRANSCRIBE_WINDOW, new QueueProperties.Spec("", 1, Duration.ofSeconds(300), 3)));
        TranscribeWindowWorker worker = new TranscribeWindowWorker(chunkings, windows, jobRepository, transcribeStage,
                QueueTestSupport.settings(), queue, properties, transactionManager,
                new QueueMetrics(new SimpleMeterRegistry()), releaser);
        queue.register(GenerationQueues.TRANSCRIBE_WINDOW, worker::handle);
        slice(releaser, "big", 5);
        slice(releaser, "small", 2);
    }

    private void slice(FairReleaser releaser, String name, int count) {
        for (int i = 0; i < count; i++) {
            windows.insertIfAbsent(GenerationWindow.pending(name + "-w" + i, "job-" + name, "file-" + name, i, i + 1,
                    i + 1, name + i));
            releaser.release(Stage.TRANSCRIBE, "job-" + name);
        }
    }

    @Test
    void 퀴즈_생성_작업마다_큐에_창_하나면_큰_문서와_작은_문서를_번갈아_전사한다() {
        // given
        arrive(1);

        // when
        int handled = queue.drain(GenerationQueues.TRANSCRIBE_WINDOW);

        // then — 작은 문서는 큰 문서의 둘째 창 뒤에 끝난다
        assertThat(handled).isEqualTo(7);
        assertThat(transcribed).containsExactly("big0", "small0", "big1", "small1", "big2", "big3", "big4");
    }

    @Test
    void 전부_세우면_먼저_온_큰_문서가_끝난_뒤에야_작은_문서를_전사한다() {
        // given
        arrive(0);

        // when
        queue.drain(GenerationQueues.TRANSCRIBE_WINDOW);

        // then
        assertThat(transcribed).containsExactly("big0", "big1", "big2", "big3", "big4", "small0", "small1");
    }

    @Test
    void 혼자일_때는_창을_꺼낼_때마다_다음_창이_서서_끊기지_않고_끝까지_전사한다() {
        // given
        FairReleaser releaser = QueueTestSupport.releaser(fairRelease, queue, 1);
        QueueProperties properties = new QueueProperties(QueueProperties.Transport.MEMORY, 20, Map.of(
                GenerationQueues.TRANSCRIBE_WINDOW, new QueueProperties.Spec("", 1, Duration.ofSeconds(300), 3)));
        queue.register(GenerationQueues.TRANSCRIBE_WINDOW, new TranscribeWindowWorker(chunkings, windows, jobRepository,
                transcribeStage, QueueTestSupport.settings(), queue, properties, transactionManager,
                new QueueMetrics(new SimpleMeterRegistry()), releaser)::handle);
        slice(releaser, "big", 5);

        // when — 창 하나를 꺼낸 직후(전사 전)에 다음 창이 이미 큐에 서 있다
        assertThat(queue.pending(GenerationQueues.TRANSCRIBE_WINDOW)).hasSize(1);
        int handled = queue.drain(GenerationQueues.TRANSCRIBE_WINDOW);

        // then
        assertThat(handled).isEqualTo(5);
        assertThat(windows.findAllByFile("job-big", "file-big")).extracting(GenerationWindow::status)
                .containsOnly(GenerationWindow.Status.DONE);
    }
}
