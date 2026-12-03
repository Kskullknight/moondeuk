package kr.moondeuk.api.review.generation.queue.application;

import kr.moondeuk.api.review.generation.queue.repository.FairReleaseRepository.Stage;
import kr.moondeuk.api.review.generation.queue.repository.FairReleaseRepository;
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
import kr.moondeuk.api.shared.infrastructure.queue.TransientTaskException;
import kr.moondeuk.api.support.AbstractPersistenceTest;

// ⓪ 파일 준비(DEV-694) — PDF 계열은 창만 잘라 창 행(PENDING)을 두고 창마다 전사 메시지, md·txt 는 원문을 창 0(DONE)으로 두고
// 청킹 신호. PREPARING 에서만 한 번 — 재전달은 다음 단계 메시지만 다시 낸다. 영구 오류는 파일 실패, 일시 오류는 재전달.
class PrepareFileWorkerTest extends AbstractPersistenceTest {

    @Autowired
    FairReleaseRepository fairRelease;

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
        when(jobRepository.findById("job-1")).thenReturn(Optional.of(job(true)));
        worker = worker(0);
        chunkings.insert(GenerationChunking.preparing("c-1", "job-1", "file-1"));
    }

    // inLine — 퀴즈 생성 작업마다 큐에 세워 둘 창 수. 0 이면 자르는 대로 전부 세운다
    private PrepareFileWorker worker(int inLine) {
        QueueProperties properties = new QueueProperties(QueueProperties.Transport.MEMORY, 20, Map.of(
                GenerationQueues.PREPARE_FILE, new QueueProperties.Spec("", 1, Duration.ofSeconds(600), 3)));
        return new PrepareFileWorker(chunkings, windows, jobRepository, contents, sourceText, transcribeStage,
                QueueTestSupport.settings(), fileCompletion, queue, properties, transactionManager,
                QueueTestSupport.releaser(fairRelease, queue, inLine));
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

    // sliceWindows 페이크 — 창을 순서대로 넘기고(DEV-702 자르는 대로 공개), 창마다 before 를 먼저 부른다. 창 수를 돌려준다
    @SuppressWarnings("unchecked")
    private void slicing(java.util.function.IntConsumer before, PdfSliceArtifact... slices) {
        org.mockito.Mockito.doAnswer(invocation -> {
            java.util.function.Consumer<PdfSliceArtifact> onWindow = invocation.getArgument(2);
            for (int i = 0; i < slices.length; i++) {
                before.accept(i);
                onWindow.accept(slices[i]);
            }
            return slices.length;
        }).when(transcribeStage).sliceWindows(any(), any(), any());
    }

    private void slicing(PdfSliceArtifact... slices) {
        slicing(i -> {
        }, slices);
    }

    private static final PdfSliceArtifact W1 = new PdfSliceArtifact("", 1, 5, 100L, "k1");
    private static final PdfSliceArtifact W2 = new PdfSliceArtifact("", 6, 8, 80L, "k2");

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
            slicing(W1, W2);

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
        void 큐에는_창_하나만_세우고_나머지는_창_행으로_차례를_기다린다() {
            // given — 퀴즈 생성 작업마다 큐에 창 하나
            contents.save(PDF);
            when(sourceText.transcribes(any())).thenReturn(true);
            slicing(W1, W2);

            // when
            worker(1).handle(envelope(1));

            // then
            List<GenerationWindow> rows = windows.findAllByFile("job-1", "file-1");
            assertThat(rows).extracting(GenerationWindow::status)
                    .containsExactly(GenerationWindow.Status.PENDING, GenerationWindow.Status.PENDING);
            assertThat(queue.pending(GenerationQueues.TRANSCRIBE_WINDOW)).extracting(QueueMessage::fromJson)
                    .extracting(QueueMessage::unitId).containsExactly(rows.get(0).id());
            assertThat(rows.get(0).publishedAt()).isNotNull();
            assertThat(rows.get(1).publishedAt()).isNull();
            assertThat(queue.pending(GenerationQueues.CHUNK_INPUT)).hasSize(1);
        }

        @Test
        void 창을_자르는_대로_넣고_다음_창을_자르기_전에_전사_메시지를_낸다() {
            // given — 둘째 창을 넘기기 직전의 상태를 본다
            contents.save(PDF);
            when(sourceText.transcribes(any())).thenReturn(true);
            List<Integer> publishedBeforeSecond = new java.util.ArrayList<>();
            List<GenerationChunking.Status> statusBeforeSecond = new java.util.ArrayList<>();
            slicing(i -> {
                if (i == 1) {
                    publishedBeforeSecond.add(queue.pending(GenerationQueues.TRANSCRIBE_WINDOW).size());
                    statusBeforeSecond.add(chunkings.find("job-1", "file-1").orElseThrow().status());
                }
            }, W1, W2);

            // when
            worker.handle(envelope(1));

            // then — 자르는 동안은 준비 중(창 수 미정), 다 자르면 창 수 확정·청킹 신호
            assertThat(publishedBeforeSecond).containsExactly(1);
            assertThat(statusBeforeSecond).containsExactly(GenerationChunking.Status.PREPARING);
            assertThat(chunkings.find("job-1", "file-1").orElseThrow())
                    .extracting(GenerationChunking::status, GenerationChunking::windowsTotal)
                    .containsExactly(GenerationChunking.Status.TRANSCRIBING, 2);
            assertThat(queue.pending(GenerationQueues.CHUNK_INPUT)).hasSize(1);
        }

        @Test
        void 자르는_도중_멈춘_파일을_다시_받으면_처음부터_자르되_이미_넣은_창은_다시_넣거나_내지_않는다() {
            // given — 첫 수신: 첫 창을 넣고 둘째 창 전에 일시 오류(워커가 죽은 것과 같다)
            contents.save(PDF);
            when(sourceText.transcribes(any())).thenReturn(true);
            slicing(i -> {
                if (i == 1) {
                    throw new IllegalStateException("일시 오류");
                }
            }, W1, W2);
            org.assertj.core.api.Assertions.assertThatThrownBy(() -> worker.handle(envelope(1)))
                    .isInstanceOf(IllegalStateException.class);
            assertThat(chunkings.find("job-1", "file-1").orElseThrow().status())
                    .isEqualTo(GenerationChunking.Status.PREPARING);
            String firstWindowId = windows.findByIndex("job-1", "file-1", 0).orElseThrow().id();
            slicing(new PdfSliceArtifact("", 1, 5, 100L, "k1-again"), W2);

            // when
            worker.handle(envelope(2));

            // then
            List<GenerationWindow> rows = windows.findAllByFile("job-1", "file-1");
            assertThat(rows).extracting(GenerationWindow::windowIndex, GenerationWindow::s3Key)
                    .containsExactly(tuple(0, "k1"), tuple(1, "k2"));
            assertThat(rows.get(0).id()).isEqualTo(firstWindowId);
            assertThat(queue.pending(GenerationQueues.TRANSCRIBE_WINDOW)).extracting(QueueMessage::fromJson)
                    .extracting(QueueMessage::unitId).containsExactly(rows.get(0).id(), rows.get(1).id());
            assertThat(chunkings.find("job-1", "file-1").orElseThrow().windowsTotal()).isEqualTo(2);
        }

        @Test
        void 자르다_영구_오류면_이미_넣은_창은_두고_파일을_실패시킨다() {
            // given — 둘째 창이 문서 한도 초과
            contents.save(PDF);
            when(sourceText.transcribes(any())).thenReturn(true);
            slicing(i -> {
                if (i == 1) {
                    throw new PdfProcessingException("창이 한도 초과");
                }
            }, W1, W2);

            // when
            worker.handle(envelope(1));

            // then
            verify(fileCompletion).fail("job-1", "file-1", QuizGenerationFailureCode.PDF_PROCESSING_FAILED, "창이 한도 초과");
            assertThat(windows.findAllByFile("job-1", "file-1")).hasSize(1);
            assertThat(queue.pending(GenerationQueues.CHUNK_INPUT)).isEmpty();
        }

        @Test
        void 자르는_도중_파일이_끝나면_남은_창을_넣지_않고_조용히_멈춘다() {
            // given — 첫 창 뒤 다른 경로가 파일을 실패로 끝냄
            contents.save(PDF);
            when(sourceText.transcribes(any())).thenReturn(true);
            slicing(i -> {
                if (i == 1) {
                    chunkings.markFailed("c-1", "UNKNOWN", "다른 경로에서 실패");
                }
            }, W1, W2);

            // when
            worker.handle(envelope(1));

            // then
            assertThat(windows.findAllByFile("job-1", "file-1")).hasSize(1);
            assertThat(queue.pending(GenerationQueues.TRANSCRIBE_WINDOW)).hasSize(1);
            assertThat(queue.pending(GenerationQueues.CHUNK_INPUT)).isEmpty();
            verify(fileCompletion, never()).fail(any(), any(), any(), any());
        }

        @Test
        void 다시_받으면_자르지_않고_아직_전사_전인_창의_메시지만_다시_낸다() {
            // given
            contents.save(PDF);
            when(sourceText.transcribes(any())).thenReturn(true);
            slicing(W1, W2);
            worker.handle(envelope(1));
            GenerationWindow first = windows.findByIndex("job-1", "file-1", 0).orElseThrow();
            windows.markDone(first.id(), "본문", 10L);

            // when
            worker.handle(envelope(2));

            // then
            verify(transcribeStage, org.mockito.Mockito.times(1)).sliceWindows(any(), any(), any());
            assertThat(windows.findAllByFile("job-1", "file-1")).hasSize(2);
            assertThat(queue.pending(GenerationQueues.TRANSCRIBE_WINDOW)).hasSize(3);
        }

        @Test
        void 창이_한도를_넘는_영구_오류면_파일을_실패시킨다() {
            // given
            contents.save(PDF);
            when(sourceText.transcribes(any())).thenReturn(true);
            org.mockito.Mockito.doThrow(new PdfProcessingException("창이 한도 초과")).when(transcribeStage)
                    .sliceWindows(any(), any(), any());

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
            verify(transcribeStage, never()).sliceWindows(any(), any(), any());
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
            verify(transcribeStage, never()).sliceWindows(any(), any(), any());
            verify(fileCompletion).fail("job-1", "file-1", QuizGenerationFailureCode.UNKNOWN,
                    "잡이 진행 중이 아님: job-1 (FAILED)");
            assertThat(queue.pending(GenerationQueues.TRANSCRIBE_WINDOW)).isEmpty();
        }
    }

    @Nested
    class 원문_형식 {

        @Test
        void 파일을_꺼내면_같은_퀴즈_생성_작업의_다음_파일을_준비_큐에_세운다() {
            // given — file-1 이 준비 큐에 서 있고 file-2 는 큐 밖에서 기다린다
            chunkings.insert(GenerationChunking.preparing("c-2", "job-1", "file-2"));
            fairRelease.release(Stage.PREPARE, "job-1", 1);
            contents.save(MD);
            when(sourceText.transcribes(any())).thenReturn(false);
            when(sourceText.readPlain(any())).thenReturn("# 세포\n\n세포는 기본 단위다.");

            // when
            worker(1).handle(envelope(1));

            // then
            assertThat(queue.pending(GenerationQueues.PREPARE_FILE)).extracting(QueueMessage::fromJson)
                    .containsExactly(QueueMessage.ofFile("job-1", "file-2"));
        }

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
            assertThatThrownBy(() -> worker.handle(envelope(1))).isInstanceOf(TransientTaskException.class).hasCauseInstanceOf(S3DownloadException.class);
            assertThat(chunkings.find("job-1", "file-1").orElseThrow().status())
                    .isEqualTo(GenerationChunking.Status.PREPARING);
        }

        // DEV-705: 저장소 읽기 실패는 인프라 오류 — 마지막 수신에도 던져 DLQ 로 보낸다(운영자가 redrive). 파일은 PREPARING 으로 남아
        // 정체 감시가 다시 내거나 포기한다. 영구 실패로 기록하면 S3 가 잠깐 막힌 것으로 파일이 조용히 빠진다
        @Test
        void 저장소_읽기_실패는_마지막_수신에도_던져_파일을_실패시키지_않는다() {
            // given
            contents.save(MD);
            when(sourceText.transcribes(any())).thenReturn(false);
            when(sourceText.readPlain(any())).thenThrow(new S3DownloadException(new RuntimeException("timeout")));

            // when & then
            assertThatThrownBy(() -> worker.handle(envelope(3))).isInstanceOf(TransientTaskException.class).hasCauseInstanceOf(S3DownloadException.class);
            assertThat(chunkings.find("job-1", "file-1").orElseThrow().status())
                    .isEqualTo(GenerationChunking.Status.PREPARING);
            verify(fileCompletion, org.mockito.Mockito.never()).fail(any(), any(), any(), any());
        }

        @Test
        void 마지막_수신이면_알_수_없는_오류는_파일_실패로_끝낸다() {
            // given
            contents.save(MD);
            when(sourceText.transcribes(any())).thenReturn(false);
            when(sourceText.readPlain(any())).thenThrow(new IllegalStateException("판정 상태 깨짐"));

            // when
            worker.handle(envelope(3));

            // then
            verify(fileCompletion).fail(org.mockito.ArgumentMatchers.eq("job-1"), org.mockito.ArgumentMatchers.eq("file-1"),
                    org.mockito.ArgumentMatchers.eq(QuizGenerationFailureCode.UNKNOWN), any());
        }
    }
}
