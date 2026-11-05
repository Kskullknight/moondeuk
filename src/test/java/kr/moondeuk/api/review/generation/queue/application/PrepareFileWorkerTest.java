package kr.moondeuk.api.review.generation.queue.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.any;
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
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.PlatformTransactionManager;

import kr.moondeuk.api.content.domain.Content;
import kr.moondeuk.api.content.domain.FileType;
import kr.moondeuk.api.content.repository.ContentRepository;
import kr.moondeuk.api.review.generation.application.staged.StagedSourceText;
import kr.moondeuk.api.review.generation.application.staged.TranscribeStage;
import kr.moondeuk.api.review.generation.domain.QuizGenerationFailureCode;
import kr.moondeuk.api.review.generation.domain.QuizGenerationJob;
import kr.moondeuk.api.review.generation.exception.PdfProcessingException;
import kr.moondeuk.api.review.generation.exception.S3DownloadException;
import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.pdf.PdfSliceArtifact;
import kr.moondeuk.api.review.generation.queue.domain.GenerationChunking;
import kr.moondeuk.api.review.generation.queue.domain.GenerationWindow;
import kr.moondeuk.api.review.generation.queue.repository.GenerationChunkingRepository;
import kr.moondeuk.api.review.generation.queue.repository.GenerationWindowRepository;
import kr.moondeuk.api.review.generation.repository.QuizGenerationJobRepository;
import kr.moondeuk.api.shared.infrastructure.queue.InMemoryTaskQueue;
import kr.moondeuk.api.shared.infrastructure.queue.QueueProperties;
import kr.moondeuk.api.shared.infrastructure.queue.TaskEnvelope;
import kr.moondeuk.api.support.AbstractPersistenceTest;

// ⓪ 파일 준비(DEV-694) — PDF 계열은 창만 잘라 창 행(PENDING)을 두고 창마다 전사 메시지, md·txt 는 원문을 창 0(DONE)으로 두고
// 청킹 신호. PREPARING 에서만 한 번 — 재전달은 다음 단계 메시지만 다시 낸다. 영구 오류는 파일 실패, 일시 오류는 재전달.
class PrepareFileWorkerTest extends AbstractPersistenceTest {

    @Autowired
    GenerationChunkingRepository chunkings;

    @Autowired
    GenerationWindowRepository windows;

    @Autowired
    ContentRepository contents;

    @Autowired
    PlatformTransactionManager transactionManager;

    final StagedSourceText sourceText = mock(StagedSourceText.class);
    final TranscribeStage transcribeStage = mock(TranscribeStage.class);
    final FileCompletion fileCompletion = mock(FileCompletion.class);
    final QuizGenerationJobRepository jobRepository = mock(QuizGenerationJobRepository.class);
    final InMemoryTaskQueue queue = InMemoryTaskQueue.manual();
    PrepareFileWorker worker;

    private static final Content PDF = Content.create("file-1", "member-1", "a.pdf", FileType.PDF, 10L, "s3://a");
    private static final Content MD = Content.create("file-1", "member-1", "a.md", FileType.MD, 10L, "s3://a");

    @BeforeEach
    void setUp() {
        QueueProperties properties = new QueueProperties(QueueProperties.Transport.MEMORY, 20, Map.of(
                GenerationQueues.PREPARE_FILE, new QueueProperties.Spec("", 1, Duration.ofSeconds(600), 3)));
        when(jobRepository.findById("job-1")).thenReturn(Optional.of(job(true)));
        worker = new PrepareFileWorker(chunkings, windows, jobRepository, contents, sourceText, transcribeStage,
                QueueTestSupport.settings(), fileCompletion, queue, properties, transactionManager);
        chunkings.insert(GenerationChunking.preparing("c-1", "job-1", "file-1"));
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

    private static TaskEnvelope envelope(int receiveCount) {
        return new TaskEnvelope(GenerationQueues.PREPARE_FILE, "m-1",
                QueueMessage.ofFile("job-1", "file-1").toJson(), receiveCount);
    }

    @Nested
    class PDF_계열 {

        @Test
        void 창을_잘라_창_행을_두고_창마다_전사_메시지를_낸다() {
            // given
            contents.save(PDF);
            when(sourceText.transcribes(any())).thenReturn(true);
            when(transcribeStage.sliceWindows(any(), any())).thenReturn(List.of(
                    new PdfSliceArtifact("", 1, 5, 100L, "k1"), new PdfSliceArtifact("", 6, 8, 80L, "k2")));

            // when
            worker.handle(envelope(1));

            // then
            assertThat(chunkings.find("job-1", "file-1").orElseThrow())
                    .extracting(GenerationChunking::status, GenerationChunking::windowsTotal)
                    .containsExactly(GenerationChunking.Status.TRANSCRIBING, 2);
            List<GenerationWindow> rows = windows.findAllByFile("job-1", "file-1");
            assertThat(rows).extracting(GenerationWindow::windowIndex, GenerationWindow::pageStart,
                    GenerationWindow::pageEnd, GenerationWindow::s3Key, GenerationWindow::status)
                    .containsExactly(tuple(0, 1, 5, "k1", GenerationWindow.Status.PENDING),
                            tuple(1, 6, 8, "k2", GenerationWindow.Status.PENDING));
            assertThat(queue.pending(GenerationQueues.TRANSCRIBE_WINDOW)).extracting(QueueMessage::fromJson)
                    .extracting(QueueMessage::unitId)
                    .containsExactly(rows.get(0).id(), rows.get(1).id());
        }

        @Test
        void 다시_받으면_자르지_않고_아직_전사_전인_창의_메시지만_다시_낸다() {
            // given
            contents.save(PDF);
            when(sourceText.transcribes(any())).thenReturn(true);
            when(transcribeStage.sliceWindows(any(), any())).thenReturn(List.of(
                    new PdfSliceArtifact("", 1, 5, 100L, "k1"), new PdfSliceArtifact("", 6, 8, 80L, "k2")));
            worker.handle(envelope(1));
            GenerationWindow first = windows.findByIndex("job-1", "file-1", 0).orElseThrow();
            windows.markDone(first.id(), "본문", 10L);

            // when
            worker.handle(envelope(2));

            // then
            verify(transcribeStage, org.mockito.Mockito.times(1)).sliceWindows(any(), any());
            assertThat(windows.findAllByFile("job-1", "file-1")).hasSize(2);
            assertThat(queue.pending(GenerationQueues.TRANSCRIBE_WINDOW)).hasSize(3);
        }

        @Test
        void 창이_한도를_넘는_영구_오류면_파일을_실패시킨다() {
            // given
            contents.save(PDF);
            when(sourceText.transcribes(any())).thenReturn(true);
            when(transcribeStage.sliceWindows(any(), any())).thenThrow(new PdfProcessingException("창이 한도 초과"));

            // when
            worker.handle(envelope(1));

            // then
            verify(fileCompletion).fail("job-1", "file-1", QuizGenerationFailureCode.PDF_PROCESSING_FAILED, "창이 한도 초과");
            assertThat(queue.pending(GenerationQueues.TRANSCRIBE_WINDOW)).isEmpty();
        }

        @Test
        void 잡_행이_없으면_자르지_않고_첫_수신에_파일을_실패시킨다() {
            // given
            contents.save(PDF);
            when(sourceText.transcribes(any())).thenReturn(true);
            when(jobRepository.findById("job-1")).thenReturn(Optional.empty());

            // when
            worker.handle(envelope(1));

            // then
            verify(transcribeStage, never()).sliceWindows(any(), any());
            verify(fileCompletion).fail("job-1", "file-1", QuizGenerationFailureCode.UNKNOWN, "잡이 없음: job-1");
            assertThat(queue.pending(GenerationQueues.TRANSCRIBE_WINDOW)).isEmpty();
        }

        @Test
        void 잡이_진행_중이_아니면_자르지_않고_첫_수신에_파일을_실패시킨다() {
            // given
            contents.save(PDF);
            when(sourceText.transcribes(any())).thenReturn(true);
            when(jobRepository.findById("job-1")).thenReturn(Optional.of(job(false)));

            // when
            worker.handle(envelope(1));

            // then
            verify(transcribeStage, never()).sliceWindows(any(), any());
            verify(fileCompletion).fail("job-1", "file-1", QuizGenerationFailureCode.UNKNOWN,
                    "잡이 진행 중이 아님: job-1 (FAILED)");
            assertThat(queue.pending(GenerationQueues.TRANSCRIBE_WINDOW)).isEmpty();
        }
    }

    @Nested
    class 원문_형식 {

        @Test
        void 원문을_창_0_으로_두고_청킹_신호를_낸다() {
            // given
            contents.save(MD);
            when(sourceText.transcribes(any())).thenReturn(false);
            when(sourceText.readPlain(any())).thenReturn("# 세포\n\n세포는 기본 단위다.");

            // when
            worker.handle(envelope(1));

            // then
            assertThat(chunkings.find("job-1", "file-1").orElseThrow())
                    .extracting(GenerationChunking::status, GenerationChunking::windowsTotal)
                    .containsExactly(GenerationChunking.Status.CHUNKING, 1);
            assertThat(windows.findByIndex("job-1", "file-1", 0).orElseThrow())
                    .extracting(GenerationWindow::status, GenerationWindow::text)
                    .containsExactly(GenerationWindow.Status.DONE, "# 세포\n\n세포는 기본 단위다.");
            assertThat(queue.pending(GenerationQueues.CHUNK_INPUT)).extracting(QueueMessage::fromJson)
                    .containsExactly(QueueMessage.ofFile("job-1", "file-1"));
        }

        @Test
        void 원문이_비면_빈_자료로_파일을_실패시킨다() {
            // given
            contents.save(MD);
            when(sourceText.transcribes(any())).thenReturn(false);
            when(sourceText.readPlain(any())).thenReturn("  \n ");

            // when
            worker.handle(envelope(1));

            // then
            verify(fileCompletion).fail(org.mockito.ArgumentMatchers.eq("job-1"), org.mockito.ArgumentMatchers.eq("file-1"),
                    org.mockito.ArgumentMatchers.eq(QuizGenerationFailureCode.EMPTY_CONTENT), any());
        }
    }

    @Nested
    class 일시_오류 {

        @Test
        void 원문_읽기가_일시_실패하면_던져서_재전달받고_상태는_그대로다() {
            // given
            contents.save(MD);
            when(sourceText.transcribes(any())).thenReturn(false);
            when(sourceText.readPlain(any())).thenThrow(new S3DownloadException(new RuntimeException("timeout")));

            // when & then
            assertThatThrownBy(() -> worker.handle(envelope(1))).isInstanceOf(S3DownloadException.class);
            assertThat(chunkings.find("job-1", "file-1").orElseThrow().status())
                    .isEqualTo(GenerationChunking.Status.PREPARING);
        }

        @Test
        void 마지막_수신이면_일시_오류도_파일_실패로_끝낸다() {
            // given
            contents.save(MD);
            when(sourceText.transcribes(any())).thenReturn(false);
            when(sourceText.readPlain(any())).thenThrow(new S3DownloadException(new RuntimeException("timeout")));

            // when
            worker.handle(envelope(3));

            // then
            verify(fileCompletion).fail(org.mockito.ArgumentMatchers.eq("job-1"), org.mockito.ArgumentMatchers.eq("file-1"),
                    org.mockito.ArgumentMatchers.eq(QuizGenerationFailureCode.SOURCE_UNAVAILABLE), any());
        }
    }
}
