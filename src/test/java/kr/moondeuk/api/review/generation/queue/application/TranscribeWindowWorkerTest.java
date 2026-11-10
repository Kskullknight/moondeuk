package kr.moondeuk.api.review.generation.queue.application;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.PlatformTransactionManager;

import kr.moondeuk.api.review.generation.application.staged.TranscribeStage;
import kr.moondeuk.api.review.generation.domain.QuizGenerationJob;
import kr.moondeuk.api.review.generation.exception.BedrockApiException;
import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.pdf.PdfSliceArtifact;
import kr.moondeuk.api.review.generation.queue.domain.GenerationChunking;
import kr.moondeuk.api.review.generation.queue.domain.GenerationWindow;
import kr.moondeuk.api.review.generation.queue.repository.GenerationChunkingRepository;
import kr.moondeuk.api.review.generation.queue.repository.GenerationWindowRepository;
import kr.moondeuk.api.review.generation.repository.QuizGenerationJobRepository;
import kr.moondeuk.api.shared.infrastructure.queue.InMemoryTaskQueue;
import kr.moondeuk.api.shared.infrastructure.queue.QueueProperties;
import kr.moondeuk.api.shared.infrastructure.queue.TaskEnvelope;
import kr.moondeuk.api.shared.infrastructure.queue.TransientTaskException;
import software.amazon.awssdk.awscore.exception.AwsErrorDetails;
import software.amazon.awssdk.awscore.exception.AwsServiceException;
import kr.moondeuk.api.support.AbstractPersistenceTest;

// ① 창 전사(DEV-694) — 창 하나를 전사해 DONE 으로 커밋한 뒤 청킹 신호를 낸다. 끝내 실패한 창(마지막 수신·DLQ)은 FAILED(빈 창)로
// 기록하고 역시 청킹 신호를 내 청킹이 멈추지 않게 한다. 이미 끝난 창을 다시 받으면 신호만 다시 낸다.
class TranscribeWindowWorkerTest extends AbstractPersistenceTest {

    @Autowired
    GenerationChunkingRepository chunkings;

    @Autowired
    GenerationWindowRepository windows;

    @Autowired
    PlatformTransactionManager transactionManager;

    final TranscribeStage transcribeStage = mock(TranscribeStage.class);
    final QuizGenerationJobRepository jobRepository = mock(QuizGenerationJobRepository.class);
    final InMemoryTaskQueue queue = InMemoryTaskQueue.manual();
    final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    TranscribeWindowWorker worker;

    @BeforeEach
    void setUp() {
        QueueProperties properties = new QueueProperties(QueueProperties.Transport.MEMORY, 20, Map.of(
                GenerationQueues.TRANSCRIBE_WINDOW, new QueueProperties.Spec("", 4, Duration.ofSeconds(300), 3),
                GenerationQueues.TRANSCRIBE_WINDOW_DLQ, new QueueProperties.Spec("", 1, Duration.ofSeconds(60), 3)));
        when(jobRepository.findById("job-1")).thenReturn(Optional.of(job(true)));
        worker = new TranscribeWindowWorker(chunkings, windows, jobRepository, transcribeStage, QueueTestSupport.settings(), queue,
                properties, transactionManager, new QueueMetrics(registry));
        chunkings.insert(GenerationChunking.preparing("c-1", "job-1", "file-1"));
        chunkings.startWindows("c-1", 2, GenerationChunking.Status.TRANSCRIBING);
        windows.insertAll(List.of(GenerationWindow.pending("w-0", "job-1", "file-1", 0, 1, 5, "k0")));
    }

    private static QuizGenerationJob job(boolean running) {
        QuizGenerationJob job = QuizGenerationJob.start("member-1", "1주차",
                List.of(new QuizGenerationJob.JobFile("file-1", "a.pdf", 1)));
        job.useQueuePipeline();
        job.run();
        if (!running) {
            job.fail("다른 파일이 먼저 끝나 잡이 실패로 끝남");
        }
        return job;
    }

    private static TaskEnvelope envelope(String queueName, int receiveCount) {
        return new TaskEnvelope(queueName, "m-1", new QueueMessage("job-1", "file-1", "w-0").toJson(), receiveCount);
    }

    @Nested
    class 전사 {

        @Test
        void 창을_전사해_DONE_으로_두고_완료_수를_올린_뒤_청킹_신호를_낸다() {
            // given
            when(transcribeStage.transcribeWindow(any(), any(), eq(QueueTestSupport.TRANSCRIBE_MODEL)))
                    .thenReturn(new TranscribeStage.WindowTranscript("<<<PAGE 1>>>\n본문", 1200L));

            // when
            worker.handle(envelope(GenerationQueues.TRANSCRIBE_WINDOW, 1));

            // then
            ArgumentCaptor<PdfSliceArtifact> slice = ArgumentCaptor.forClass(PdfSliceArtifact.class);
            verify(transcribeStage).transcribeWindow(slice.capture(), any(), any());
            assertThat(slice.getValue()).extracting(PdfSliceArtifact::pageStart, PdfSliceArtifact::pageEnd,
                    PdfSliceArtifact::s3Key).containsExactly(1, 5, "k0");
            GenerationWindow window = windows.findById("w-0").orElseThrow();
            assertThat(window.status()).isEqualTo(GenerationWindow.Status.DONE);
            assertThat(window.text()).isEqualTo("<<<PAGE 1>>>\n본문");
            assertThat(window.durationMs()).isEqualTo(1200L);
            assertThat(chunkings.find("job-1", "file-1").orElseThrow().windowsDone()).isEqualTo(1);
            assertThat(queue.pending(GenerationQueues.CHUNK_INPUT)).extracting(QueueMessage::fromJson)
                    .containsExactly(new QueueMessage("job-1", "file-1", "w-0"));
        }

        @Test
        void 이미_끝난_창은_전사하지_않고_청킹_신호만_다시_낸다() {
            // given
            windows.markDone("w-0", "본문", 10L);

            // when
            worker.handle(envelope(GenerationQueues.TRANSCRIBE_WINDOW, 2));

            // then
            verify(transcribeStage, never()).transcribeWindow(any(), any(), any());
            assertThat(queue.pending(GenerationQueues.CHUNK_INPUT)).hasSize(1);
        }
    }

    @Nested
    class 실패 {

        @Test
        void 일시_오류는_던져서_재전달받고_창은_그대로다() {
            // given — 벤더 스로틀(429)은 인프라 일시 오류: TransientTaskException 으로 감싸 러너가 가시성을 줄이지 않게(DEV-705)
            AwsServiceException throttled = AwsServiceException.builder().statusCode(429)
                    .awsErrorDetails(AwsErrorDetails.builder().errorCode("ThrottlingException").errorMessage("throttled").build())
                    .build();
            when(transcribeStage.transcribeWindow(any(), any(), any()))
                    .thenThrow(new BedrockApiException("ThrottlingException", 429, throttled));

            // when & then
            assertThatThrownBy(() -> worker.handle(envelope(GenerationQueues.TRANSCRIBE_WINDOW, 1)))
                    .isInstanceOf(TransientTaskException.class).hasCauseInstanceOf(BedrockApiException.class);
            assertThat(windows.findById("w-0").orElseThrow().status()).isEqualTo(GenerationWindow.Status.PENDING);
            assertThat(queue.pending(GenerationQueues.CHUNK_INPUT)).isEmpty();
        }

        @Test
        void 마지막_수신이면_빈_창으로_실패를_기록하고_청킹_신호를_낸다() {
            // given
            when(transcribeStage.transcribeWindow(any(), any(), any())).thenThrow(new BedrockApiException(new RuntimeException("throttled")));

            // when
            worker.handle(envelope(GenerationQueues.TRANSCRIBE_WINDOW, 3));

            // then
            assertThat(registry.get("quiz.generation.queue.unit_failed").tag("stage", "window").counter().count()).isEqualTo(1);
            assertThat(windows.findById("w-0").orElseThrow().status()).isEqualTo(GenerationWindow.Status.FAILED);
            assertThat(chunkings.find("job-1", "file-1").orElseThrow().windowsFailed()).isEqualTo(1);
            assertThat(queue.pending(GenerationQueues.CHUNK_INPUT)).hasSize(1);
        }

        @Test
        void 잡_행이_없으면_전사하지_않고_첫_수신에_빈_창으로_기록하고_청킹_신호를_낸다() {
            // given
            when(jobRepository.findById("job-1")).thenReturn(Optional.empty());

            // when
            worker.handle(envelope(GenerationQueues.TRANSCRIBE_WINDOW, 1));

            // then
            verify(transcribeStage, never()).transcribeWindow(any(), any(), any());
            assertThat(windows.findById("w-0").orElseThrow().status()).isEqualTo(GenerationWindow.Status.FAILED);
            assertThat(chunkings.find("job-1", "file-1").orElseThrow().windowsFailed()).isEqualTo(1);
            assertThat(queue.pending(GenerationQueues.CHUNK_INPUT)).hasSize(1);
        }

        @Test
        void 잡이_진행_중이_아니면_전사하지_않고_첫_수신에_빈_창으로_기록하고_청킹_신호를_낸다() {
            // given
            when(jobRepository.findById("job-1")).thenReturn(Optional.of(job(false)));

            // when
            worker.handle(envelope(GenerationQueues.TRANSCRIBE_WINDOW, 1));

            // then
            verify(transcribeStage, never()).transcribeWindow(any(), any(), any());
            GenerationWindow window = windows.findById("w-0").orElseThrow();
            assertThat(window.status()).isEqualTo(GenerationWindow.Status.FAILED);
            assertThat(window.errorMessage()).isEqualTo("잡이 진행 중이 아님: job-1 (FAILED)");
            assertThat(queue.pending(GenerationQueues.CHUNK_INPUT)).hasSize(1);
        }

        // DEV-705: 파일이 이미 끝났으면(준비 영구 오류·청킹 거듭 실패·정체 포기) 그 파일의 창을 전사해도 둘 곳이 없다
        @Test
        void 파일이_이미_실패했으면_전사하지_않고_첫_수신에_빈_창으로_기록하고_청킹_신호를_낸다() {
            // given
            chunkings.markFailed("c-1", "UNKNOWN", "파일 준비가 멈췼습니다.");

            // when
            worker.handle(envelope(GenerationQueues.TRANSCRIBE_WINDOW, 1));

            // then
            verify(transcribeStage, never()).transcribeWindow(any(), any(), any());
            GenerationWindow window = windows.findById("w-0").orElseThrow();
            assertThat(window.status()).isEqualTo(GenerationWindow.Status.FAILED);
            assertThat(window.errorMessage()).isEqualTo("파일이 이미 끝남: file-1 (FAILED)");
            assertThat(queue.pending(GenerationQueues.CHUNK_INPUT)).hasSize(1);
        }

        @Test
        void DLQ_로_간_창은_빈_창으로_기록하고_청킹_신호를_낸다() {
            // when
            worker.handleDeadLetter(envelope(GenerationQueues.TRANSCRIBE_WINDOW_DLQ, 1));

            // then
            assertThat(windows.findById("w-0").orElseThrow().status()).isEqualTo(GenerationWindow.Status.FAILED);
            assertThat(chunkings.find("job-1", "file-1").orElseThrow().windowsFailed()).isEqualTo(1);
            assertThat(queue.pending(GenerationQueues.CHUNK_INPUT)).hasSize(1);
        }

        @Test
        void DLQ_보다_전사가_먼저_끝났으면_결과를_지우지_않고_신호만_낸다() {
            // given
            windows.markDone("w-0", "본문", 10L);

            // when
            worker.handleDeadLetter(envelope(GenerationQueues.TRANSCRIBE_WINDOW_DLQ, 1));

            // then
            assertThat(windows.findById("w-0").orElseThrow().status()).isEqualTo(GenerationWindow.Status.DONE);
            assertThat(chunkings.find("job-1", "file-1").orElseThrow().windowsFailed()).isZero();
            assertThat(registry.find("quiz.generation.queue.unit_failed").counter()).isNull();
            assertThat(queue.pending(GenerationQueues.CHUNK_INPUT)).hasSize(1);
        }
    }
}
