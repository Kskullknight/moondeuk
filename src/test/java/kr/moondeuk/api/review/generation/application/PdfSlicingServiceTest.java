package kr.moondeuk.api.review.generation.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import kr.moondeuk.api.content.domain.Content;
import kr.moondeuk.api.content.domain.FileType;
import kr.moondeuk.api.content.exception.SourceConversionException;
import kr.moondeuk.api.content.infrastructure.office.OfficePdfRenderer;
import kr.moondeuk.api.review.generation.application.dto.PdfSplitPreviewResult;
import kr.moondeuk.api.review.generation.exception.PdfParseException;
import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.pdf.PdfFixtures;
import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.pdf.PdfSliceParams;
import kr.moondeuk.api.support.FakePdfSliceStore;

class PdfSlicingServiceTest {

    private static final String URL = "https://bucket.s3.us-east-1.amazonaws.com/member/m/deck.pdf";

    private static byte[] pdfBytes(String... pages) throws IOException {
        try (PDDocument document = PdfFixtures.documentWithPages(pages);
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            document.save(out);
            return out.toByteArray();
        }
    }

    @Test
    void 콘텐츠를_내려받아_슬라이스하고_manifest와_previewId를_돌려준다() throws IOException {
        // given
        byte[] bytes = pdfBytes("one", "two", "three");
        FakePdfSliceStore store = new FakePdfSliceStore();
        PdfSlicingService service = new PdfSlicingService(url -> bytes, store, new FileFanoutLimiter(1), true, 1754, 1169, 0.7f);
        Content content = Content.create("c1", "m", "deck.pdf", FileType.PDF, bytes.length, URL);

        // when
        PdfSplitPreviewResult result = service.slice("m", content, PdfSliceParams.byteBudget(4_718_592L, 2));

        // then
        assertThat(result.slices()).hasSize(2);
        assertThat(store.manifestOf("m", result.previewId())).hasSize(2);
        assertThat(store.urlOf(result.slices().get(0).s3Key())).contains(result.slices().get(0).s3Key());
    }

    // DEV-629: 자르기 직전에 쪽 방향을 판정해 누운 쪽의 /Rotate 를 고친다 — 슬라이스 PDF 에 고친 값이 실린다
    @Nested
    class 쪽_회전_보정 {

        private final java.util.concurrent.atomic.AtomicInteger calls = new java.util.concurrent.atomic.AtomicInteger();

        // 1쪽만 "C"(원본 칸 B 다음 = 시계 90) 0.9, 나머지는 원본 칸(정방향)을 고르는 판정 페이크
        private PdfSlicingService service(byte[] bytes, FakePdfSliceStore store, boolean enabled, boolean fail) {
            kr.moondeuk.api.review.generation.infrastructure.ai.DecisionClient client = (model, input, detail, q) -> {
                int call = calls.incrementAndGet();
                if (fail) {
                    throw new IllegalStateException("Decisions 장애");
                }
                String choice = call == 1 ? "C" : List.of("A", "B", "C", "D").get(call % 4);
                return new kr.moondeuk.api.review.generation.infrastructure.ai.DecisionClient.ChoiceDecision(choice,
                        List.of(new kr.moondeuk.api.review.generation.infrastructure.ai.DecisionClient.Probability(
                                choice, 0.9)), 0.9, null, 3000, 10);
            };
            kr.moondeuk.api.review.generation.application.rotation.PageRotationDetector detector =
                    new kr.moondeuk.api.review.generation.application.rotation.PageRotationDetector(client,
                            new kr.moondeuk.api.review.generation.infrastructure.ai.LlmConcurrencyLimiter(8),
                            new org.springframework.core.task.SyncTaskExecutor(),
                            new kr.moondeuk.api.review.generation.application.rotation.PdfRotationProperties(
                                    enabled, 0.7, null, 128, null),
                            new io.micrometer.core.instrument.simple.SimpleMeterRegistry());
            return new PdfSlicingService(url -> bytes, store, new FileFanoutLimiter(1), detector,
                    new kr.moondeuk.api.review.generation.infrastructure.ai.splitter.pdf.PageImageRenderer(),
                    new kr.moondeuk.api.review.generation.infrastructure.ai.splitter.pdf.PdfPageRotator(), null,
                    true, 1754, 1169, 0.7f);
        }

        private List<Integer> rotationsOf(FakePdfSliceStore store, PdfSplitPreviewResult result) throws IOException {
            List<Integer> rotations = new ArrayList<>();
            for (var slice : result.slices()) {
                try (PDDocument document = org.apache.pdfbox.Loader.loadPDF(store.sliceBytes(slice.s3Key()))) {
                    document.getPages().forEach(page -> rotations.add(page.getRotation()));
                }
            }
            return rotations;
        }

        @Test
        void 켜져_있으면_PDF_모든_쪽을_판정하고_누운_쪽만_Rotate_를_고친다() throws IOException {
            byte[] bytes = pdfBytes("one", "two", "three");
            FakePdfSliceStore store = new FakePdfSliceStore();
            Content content = Content.create("c1", "m", "scan.pdf", FileType.PDF, bytes.length, URL);

            PdfSplitPreviewResult result = service(bytes, store, true, false)
                    .slice("m", content, PdfSliceParams.fixedPages(2, 0));

            assertThat(calls.get()).isEqualTo(3);
            assertThat(rotationsOf(store, result)).containsExactly(90, 0, 0);
        }

        @Test
        void 꺼져_있거나_PPT_면_판정하지_않는다() throws IOException {
            byte[] bytes = pdfBytes("one", "two");
            FakePdfSliceStore store = new FakePdfSliceStore();

            PdfSplitPreviewResult off = service(bytes, store, false, false).slice("m",
                    Content.create("c1", "m", "scan.pdf", FileType.PDF, bytes.length, URL), PdfSliceParams.fixedPages(2, 0));
            PdfSplitPreviewResult pptx = service(bytes, store, true, false).slice("m",
                    Content.create("c2", "m", "deck.pptx", FileType.PPTX, bytes.length, URL), PdfSliceParams.fixedPages(2, 0));

            assertThat(calls.get()).isZero();
            assertThat(rotationsOf(store, off)).containsExactly(0, 0);
            assertThat(rotationsOf(store, pptx)).containsExactly(0, 0);
        }

        @Test
        void 판정이_실패해도_원본_그대로_자른다() throws IOException {
            byte[] bytes = pdfBytes("one", "two");
            FakePdfSliceStore store = new FakePdfSliceStore();
            Content content = Content.create("c1", "m", "scan.pdf", FileType.PDF, bytes.length, URL);

            PdfSplitPreviewResult result = service(bytes, store, true, true)
                    .slice("m", content, PdfSliceParams.fixedPages(2, 0));

            assertThat(result.slices()).hasSize(1);
            assertThat(rotationsOf(store, result)).containsExactly(0, 0);
        }
    }

    // DEV-615: 다운로드→파싱→직렬화→렌더→저장이 전부 파일 팬아웃 리미터 안에서 돈다 — 파일 하나당 수백 MB 를 먹는 구간
    @Nested
    class 파일_팬아웃_상한 {

        // 저장 호출이 슬라이싱 한복판이라 여기서 동시 진행 수를 잰다
        class CountingStore extends FakePdfSliceStore {
            final AtomicInteger inFlight = new AtomicInteger();
            final AtomicInteger peak = new AtomicInteger();

            @Override
            public String storeSlice(String memberId, String previewId, int sliceIndex, byte[] pdfBytes) {
                peak.accumulateAndGet(inFlight.incrementAndGet(), Math::max);
                try {
                    Thread.sleep(20);
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                } finally {
                    inFlight.decrementAndGet();
                }
                return super.storeSlice(memberId, previewId, sliceIndex, pdfBytes);
            }
        }

        @Test
        void 슬라이싱은_리미터_허용치를_넘어_동시에_돌지_않는다() throws Exception {
            // given — 허용 1, 파일 3개를 가상 스레드로 동시에 슬라이스
            byte[] bytes = pdfBytes("one", "two", "three");
            CountingStore store = new CountingStore();
            PdfSlicingService service = new PdfSlicingService(url -> bytes, store, new FileFanoutLimiter(1),
                    true, 1754, 1169, 0.7f);
            Content content = Content.create("c1", "m", "deck.pdf", FileType.PDF, bytes.length, URL);
            CountDownLatch done = new CountDownLatch(3);
            List<Throwable> failures = new ArrayList<>();
            for (int i = 0; i < 3; i++) {
                Thread.ofVirtual().start(() -> {
                    try {
                        service.slice("m", content, PdfSliceParams.byteBudget(4_718_592L, 2));
                    } catch (Throwable t) {
                        synchronized (failures) {
                            failures.add(t);
                        }
                    } finally {
                        done.countDown();
                    }
                });
            }

            // when
            done.await();

            // then
            assertThat(failures).isEmpty();
            assertThat(store.peak.get()).isEqualTo(1);
        }
    }

    // DEV-627: 단계 생성 경로는 doc·docx 도 전사한다 — 다운로드한 원본을 LibreOffice 로 렌더한 PDF 를 자른다
    @Nested
    class 오피스_문서_렌더 {

        private final byte[] original = "docx 원본".getBytes();
        private final OfficePdfRenderer renderer = mock(OfficePdfRenderer.class);

        private PdfSlicingService service(FakePdfSliceStore store) {
            return new PdfSlicingService(url -> original, store, new FileFanoutLimiter(1), null, null, null, renderer,
                    true, 1754, 1169, 0.7f);
        }

        @Test
        void docx_콘텐츠는_렌더한_PDF로_자른다() throws IOException {
            // given
            byte[] rendered = pdfBytes("one", "two", "three");
            when(renderer.render(FileType.DOCX, original)).thenReturn(new OfficePdfRenderer.RenderedPdf(rendered, 3));
            Content content = Content.create("c1", "m", "notes.docx", FileType.DOCX, original.length, URL);

            // when
            PdfSplitPreviewResult result = service(new FakePdfSliceStore())
                    .slice("m", content, PdfSliceParams.fixedPages(5, 0));

            // then
            assertThat(result.slices()).hasSize(1);
            assertThat(result.slices().get(0).pageStart()).isEqualTo(1);
            assertThat(result.slices().get(0).pageEnd()).isEqualTo(3);
            verify(renderer).render(FileType.DOCX, original);
        }

        @Test
        void docx_렌더_실패는_사용자용_문구의_PdfParseException() {
            // given: soffice 종료 코드·로그 꼬리가 잡의 errorMessage 로 앱에 내려가지 않게 감싼다(원인은 cause 로 남는다)
            SourceConversionException failure = new SourceConversionException(FileType.DOCX,
                    "soffice 종료 코드 1: Error: source file could not be loaded", null);
            when(renderer.render(any(), any())).thenThrow(failure);
            Content content = Content.create("c1", "m", "broken.docx", FileType.DOCX, original.length, URL);

            // when & then
            assertThatThrownBy(() -> service(new FakePdfSliceStore()).slice("m", content, PdfSliceParams.fixedPages(5, 0)))
                    .isInstanceOf(PdfParseException.class)
                    .hasMessage("문서를 열 수 없습니다 (손상되었거나 암호로 보호된 파일)")
                    .hasCause(failure);
        }

        @Test
        void 준비한_docx는_여러_번_잘라도_한_번만_렌더한다() throws IOException {
            // given
            byte[] rendered = pdfBytes("one", "two", "three");
            when(renderer.render(FileType.DOCX, original)).thenReturn(new OfficePdfRenderer.RenderedPdf(rendered, 3));
            Content content = Content.create("c1", "m", "notes.docx", FileType.DOCX, original.length, URL);
            PdfSlicingService service = service(new FakePdfSliceStore());

            // when
            PdfSplitPreviewResult windows;
            PdfSplitPreviewResult pages;
            try (PdfSlicingService.PreparedPdf prepared = service.prepare(content)) {
                windows = service.slice("m", content, prepared, PdfSliceParams.fixedPages(5, 0));
                pages = service.slice("m", content, prepared, PdfSliceParams.fixedPages(1, 0));
            }

            // then
            assertThat(windows.slices()).hasSize(1);
            assertThat(pages.slices()).hasSize(3);
            verify(renderer, org.mockito.Mockito.times(1)).render(any(), any());
        }

        @Test
        void pdf_콘텐츠는_렌더러를_부르지_않는다() throws IOException {
            // given
            byte[] bytes = pdfBytes("one");
            PdfSlicingService service = new PdfSlicingService(url -> bytes, new FakePdfSliceStore(),
                    new FileFanoutLimiter(1), null, null, null, renderer, true, 1754, 1169, 0.7f);
            Content content = Content.create("c1", "m", "deck.pdf", FileType.PDF, bytes.length, URL);

            // when
            service.slice("m", content, PdfSliceParams.fixedPages(5, 0));

            // then
            verifyNoInteractions(renderer);
        }
    }
}
