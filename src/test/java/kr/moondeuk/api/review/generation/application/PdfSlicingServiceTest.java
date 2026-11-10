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
                                    enabled, 0.7, null, 128, null, null),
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
                    .slice("m", content, PdfSliceParams.fixedPages(2, 0, 4_718_592L));

            assertThat(calls.get()).isEqualTo(3);
            assertThat(rotationsOf(store, result)).containsExactly(90, 0, 0);
        }

        @Test
        void 꺼져_있거나_PPT_면_판정하지_않는다() throws IOException {
            byte[] bytes = pdfBytes("one", "two");
            FakePdfSliceStore store = new FakePdfSliceStore();

            PdfSplitPreviewResult off = service(bytes, store, false, false).slice("m",
                    Content.create("c1", "m", "scan.pdf", FileType.PDF, bytes.length, URL), PdfSliceParams.fixedPages(2, 0, 4_718_592L));
            PdfSplitPreviewResult pptx = service(bytes, store, true, false).slice("m",
                    Content.create("c2", "m", "deck.pptx", FileType.PPTX, bytes.length, URL), PdfSliceParams.fixedPages(2, 0, 4_718_592L));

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
                    .slice("m", content, PdfSliceParams.fixedPages(2, 0, 4_718_592L));

            assertThat(result.slices()).hasSize(1);
            assertThat(rotationsOf(store, result)).containsExactly(0, 0);
        }
    }

    // 큰 문서는 균등 표본만 렌더·판정하고, 표본이 모두 정방향이면 나머지 쪽을 건너뛴다 — 전체 렌더가 팬아웃 퍼밋을 오래 쥐어
    // 뒤 잡이 줄 서던 문제(2026-11-05 prod, 117쪽 렌더 759초). 표본에 정방향이 아닌 쪽이 있으면 전체를 판정한다
    @Nested
    class 쪽_회전_표본 {

        private static final List<String> LABELS = List.of("A", "B", "C", "D");

        // 판정 페이크가 어느 쪽을 판정 중인지 알 수 있게 렌더한 쪽을 순서대로 남긴다
        private final List<Integer> rendered = new java.util.concurrent.CopyOnWriteArrayList<>();
        private final java.util.Map<Integer, String> verdicts = new java.util.concurrent.ConcurrentHashMap<>();
        private final java.util.Set<Integer> renderFailures = java.util.concurrent.ConcurrentHashMap.newKeySet();
        private final FakePdfSliceStore store = new FakePdfSliceStore();

        private kr.moondeuk.api.review.generation.infrastructure.ai.DecisionClient.ChoiceDecision decision(
                String choice, double probability) {
            return new kr.moondeuk.api.review.generation.infrastructure.ai.DecisionClient.ChoiceDecision(choice,
                    List.of(new kr.moondeuk.api.review.generation.infrastructure.ai.DecisionClient.Probability(
                            choice, probability)), probability, null, 3000, 10);
        }

        // 원본(0°) 칸은 page % 4, 그 다음 칸이 시계 90
        private kr.moondeuk.api.review.generation.infrastructure.ai.DecisionClient scriptedClient() {
            return (model, input, detail, question) -> {
                int page = rendered.get(rendered.size() - 1);
                int origin = Math.floorMod(page, 4);
                return switch (verdicts.getOrDefault(page, "upright")) {
                    case "rotated" -> decision(LABELS.get((origin + 1) % 4), 0.9);
                    case "low" -> decision(LABELS.get((origin + 1) % 4), 0.5);
                    case "unreadable" -> decision("unreadable", 0.9);
                    case "error" -> throw new IllegalStateException("Decisions 장애");
                    default -> decision(LABELS.get(origin), 0.9);
                };
            };
        }

        private kr.moondeuk.api.review.generation.infrastructure.ai.splitter.pdf.PageImageRenderer recordingRenderer() {
            return new kr.moondeuk.api.review.generation.infrastructure.ai.splitter.pdf.PageImageRenderer() {
                @Override
                public PageImage renderPage(org.apache.pdfbox.rendering.PDFRenderer renderer, PDDocument document,
                                            int page, int longEdgePx) {
                    if (renderFailures.contains(page)) {
                        throw new IllegalStateException("렌더 실패: " + page);
                    }
                    rendered.add(page);
                    return super.renderPage(renderer, document, page, longEdgePx);
                }
            };
        }

        private PdfSlicingService service(byte[] bytes, boolean enabled,
                                          kr.moondeuk.api.review.generation.infrastructure.ai.DecisionClient client,
                                          org.springframework.core.task.TaskExecutor executor,
                                          FileFanoutLimiter limiter) {
            kr.moondeuk.api.review.generation.application.rotation.PageRotationDetector detector =
                    new kr.moondeuk.api.review.generation.application.rotation.PageRotationDetector(client,
                            new kr.moondeuk.api.review.generation.infrastructure.ai.LlmConcurrencyLimiter(8), executor,
                            new kr.moondeuk.api.review.generation.application.rotation.PdfRotationProperties(
                                    enabled, 0.7, null, 128, null, 5),
                            new io.micrometer.core.instrument.simple.SimpleMeterRegistry());
            return new PdfSlicingService(url -> bytes, store, limiter, detector, recordingRenderer(),
                    new kr.moondeuk.api.review.generation.infrastructure.ai.splitter.pdf.PdfPageRotator(), null,
                    true, 1754, 1169, 0.7f);
        }

        private PdfSlicingService service(byte[] bytes) {
            return service(bytes, true, scriptedClient(), new org.springframework.core.task.SyncTaskExecutor(),
                    new FileFanoutLimiter(1));
        }

        private byte[] pages(int count) throws IOException {
            return pdfBytes(java.util.stream.IntStream.rangeClosed(1, count).mapToObj(String::valueOf)
                    .toArray(String[]::new));
        }

        private PdfSplitPreviewResult slice(PdfSlicingService service, byte[] bytes, FileType type) {
            Content content = Content.create("c1", "m", "scan.pdf", type, bytes.length, URL);
            return service.slice("m", content, PdfSliceParams.fixedPages(20, 0, 4_718_592L));
        }

        private List<Integer> rotationsOf(PdfSplitPreviewResult result) throws IOException {
            List<Integer> rotations = new ArrayList<>();
            for (var slice : result.slices()) {
                try (PDDocument document = org.apache.pdfbox.Loader.loadPDF(store.sliceBytes(slice.s3Key()))) {
                    document.getPages().forEach(page -> rotations.add(page.getRotation()));
                }
            }
            return rotations;
        }

        @Test
        void 직접_디코드된_쪽은_렌더하지_않고_그_이미지로_판정한다() throws IOException {
            // given — 홀수 쪽만 직접 디코드가 되는 문서(JPX 스캔 쪽과 일반 쪽이 섞인 경우)
            byte[] bytes = pages(9);
            List<Integer> direct = new ArrayList<>();
            kr.moondeuk.api.review.generation.infrastructure.ai.splitter.pdf.JpxPageImageSource source =
                    new kr.moondeuk.api.review.generation.infrastructure.ai.splitter.pdf.JpxPageImageSource(
                            (jpx, reduce) -> java.util.Optional.empty(), true) {
                        @Override
                        public java.util.Optional<kr.moondeuk.api.review.generation.infrastructure.ai.splitter.pdf.PageImageRenderer.PageImage> extract(PDDocument document, int page, int longEdgePx) {
                            if (page % 2 == 0) {
                                return java.util.Optional.empty();
                            }
                            direct.add(page);
                            return java.util.Optional.of(new kr.moondeuk.api.review.generation.infrastructure.ai.splitter.pdf.PageImageRenderer.PageImage(page, 0, 8, 8,
                                    kr.moondeuk.api.review.generation.infrastructure.ai.splitter.pdf.PageImageRenderer
                                            .toJpeg(new java.awt.image.BufferedImage(8, 8,
                                                    java.awt.image.BufferedImage.TYPE_INT_RGB))));
                        }
                    };
            kr.moondeuk.api.review.generation.application.rotation.PageRotationDetector detector =
                    new kr.moondeuk.api.review.generation.application.rotation.PageRotationDetector(
                            (model, input, detail, question) -> decision("unreadable", 0.9),
                            new kr.moondeuk.api.review.generation.infrastructure.ai.LlmConcurrencyLimiter(8),
                            new org.springframework.core.task.SyncTaskExecutor(),
                            new kr.moondeuk.api.review.generation.application.rotation.PdfRotationProperties(
                                    true, 0.7, null, 128, null, 9),
                            new io.micrometer.core.instrument.simple.SimpleMeterRegistry());
            PdfSlicingService service = new PdfSlicingService(url -> bytes, store, new FileFanoutLimiter(1), detector,
                    recordingRenderer(), source,
                    new kr.moondeuk.api.review.generation.infrastructure.ai.splitter.pdf.PdfPageRotator(), null,
                    true, 1754, 1169, 0.7f);

            // when
            slice(service, bytes, FileType.PDF);

            // then — 직접 디코드된 쪽(홀수)은 렌더되지 않는다
            assertThat(direct).containsExactly(1, 3, 5, 7, 9);
            assertThat(rendered).containsExactly(2, 4, 6, 8);
        }

        @Test
        void 균등_표본이_모두_정방향이면_나머지_쪽은_렌더도_판정도_하지_않는다() throws IOException {
            byte[] bytes = pages(9);

            PdfSplitPreviewResult result = slice(service(bytes), bytes, FileType.PDF);

            assertThat(rendered).containsExactly(1, 3, 5, 7, 9);
            assertThat(rotationsOf(result)).containsOnly(0);
        }

        @Test
        void 다섯쪽_이하_문서는_전체를_판정하고_추가_렌더가_없다() throws IOException {
            byte[] bytes = pages(5);
            verdicts.put(3, "rotated");

            PdfSplitPreviewResult result = slice(service(bytes), bytes, FileType.PDF);

            assertThat(rendered).containsExactly(1, 2, 3, 4, 5);
            assertThat(rotationsOf(result)).containsExactly(0, 0, 90, 0, 0);
        }

        @Test
        void 다수와_가로세로_방향이_다른_쪽은_표본에_더한다() throws IOException {
            byte[] bytes;
            try (PDDocument document = PdfFixtures.documentWithPages("1", "2", "3", "4", "5", "6", "7", "8", "9");
                 ByteArrayOutputStream out = new ByteArrayOutputStream()) {
                org.apache.pdfbox.pdmodel.common.PDRectangle box = document.getPage(3).getMediaBox();
                document.getPage(3).setMediaBox(new org.apache.pdfbox.pdmodel.common.PDRectangle(
                        box.getHeight(), box.getWidth()));
                document.save(out);
                bytes = out.toByteArray();
            }

            slice(service(bytes), bytes, FileType.PDF);

            assertThat(rendered).containsExactly(1, 3, 4, 5, 7, 9);
        }

        @Test
        void 표본에_누운_쪽이_있으면_전체를_판정하고_누운_쪽을_모두_고친다() throws IOException {
            byte[] bytes = pages(9);
            verdicts.put(3, "rotated");
            verdicts.put(4, "rotated");

            PdfSplitPreviewResult result = slice(service(bytes), bytes, FileType.PDF);

            assertThat(rendered).containsExactlyInAnyOrder(1, 2, 3, 4, 5, 6, 7, 8, 9);
            assertThat(rotationsOf(result)).containsExactly(0, 0, 90, 90, 0, 0, 0, 0, 0);
        }

        @Test
        void 표본에_문턱_미달이_있으면_나머지_쪽도_판정한다() throws IOException {
            byte[] bytes = pages(9);
            verdicts.put(3, "low");

            slice(service(bytes), bytes, FileType.PDF);

            assertThat(rendered).containsExactlyInAnyOrder(1, 2, 3, 4, 5, 6, 7, 8, 9);
        }

        @Test
        void 표본에_판독_불가가_있으면_나머지_쪽도_판정한다() throws IOException {
            byte[] bytes = pages(9);
            verdicts.put(3, "unreadable");

            slice(service(bytes), bytes, FileType.PDF);

            assertThat(rendered).containsExactlyInAnyOrder(1, 2, 3, 4, 5, 6, 7, 8, 9);
        }

        @Test
        void 표본에_판정_오류가_있으면_나머지_쪽도_판정한다() throws IOException {
            byte[] bytes = pages(9);
            verdicts.put(3, "error");

            slice(service(bytes), bytes, FileType.PDF);

            assertThat(rendered).containsExactlyInAnyOrder(1, 2, 3, 4, 5, 6, 7, 8, 9);
        }

        @Test
        void 표본_판정을_기다리는_동안_팬아웃_퍼밋을_쥐지_않는다() throws Exception {
            byte[] bytes = pages(9);
            CountDownLatch judging = new CountDownLatch(5);
            CountDownLatch release = new CountDownLatch(1);
            kr.moondeuk.api.review.generation.infrastructure.ai.DecisionClient blocking =
                    (model, input, detail, question) -> {
                        judging.countDown();
                        try {
                            release.await();
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                        }
                        return decision("unreadable", 0.9);
                    };
            FileFanoutLimiter limiter = new FileFanoutLimiter(1);
            org.springframework.core.task.SimpleAsyncTaskExecutor executor =
                    new org.springframework.core.task.SimpleAsyncTaskExecutor("test-");
            executor.setVirtualThreads(true);
            PdfSlicingService service = service(bytes, true, blocking, executor, limiter);
            java.util.concurrent.CompletableFuture<PdfSplitPreviewResult> running =
                    java.util.concurrent.CompletableFuture.supplyAsync(() -> slice(service, bytes, FileType.PDF));

            try {
                assertThat(judging.await(10, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
                java.util.concurrent.CompletableFuture<String> other =
                        java.util.concurrent.CompletableFuture.supplyAsync(() -> limiter.run(() -> "got"));

                assertThat(other.get(5, java.util.concurrent.TimeUnit.SECONDS)).isEqualTo("got");
            } finally {
                release.countDown();
            }
            running.get(10, java.util.concurrent.TimeUnit.SECONDS);
        }

        @Test
        void 나머지_쪽_렌더가_실패하면_원본_그대로_자른다() throws IOException {
            byte[] bytes = pages(9);
            verdicts.put(3, "rotated");
            renderFailures.add(2);

            PdfSplitPreviewResult result = slice(service(bytes), bytes, FileType.PDF);

            assertThat(rotationsOf(result)).containsOnly(0);
        }

        @Test
        void 보정이_꺼져_있으면_표본_판정도_하지_않는다() throws IOException {
            byte[] bytes = pages(9);

            slice(service(bytes, false, scriptedClient(), new org.springframework.core.task.SyncTaskExecutor(),
                    new FileFanoutLimiter(1)), bytes, FileType.PDF);

            assertThat(rendered).isEmpty();
        }

        @Test
        void PDF가_아니면_표본_판정도_하지_않는다() throws IOException {
            byte[] bytes = pages(9);

            slice(service(bytes), bytes, FileType.PPTX);

            assertThat(rendered).isEmpty();
        }

        // DEV-701: 글자 레이어 쪽은 글자 방향으로 정하고 렌더·판정에서 뺀다 — 표본·전체 판정은 나머지(스캔·이미지) 쪽 사이에서만.
        // spec 한 글자 = 한 쪽: T 정방향 본문, L 반시계 90 으로 누워 쓰인 본문, S 글자 없는 쪽(스캔 흉내)
        private byte[] layered(String spec) throws IOException {
            try (PDDocument document = new PDDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
                for (char kind : spec.toCharArray()) {
                    org.apache.pdfbox.pdmodel.PDPage page = new org.apache.pdfbox.pdmodel.PDPage();
                    document.addPage(page);
                    if (kind == 'S') {
                        continue;
                    }
                    try (org.apache.pdfbox.pdmodel.PDPageContentStream content =
                                 new org.apache.pdfbox.pdmodel.PDPageContentStream(document, page)) {
                        for (int row = 0; row < 3; row++) {
                            content.beginText();
                            content.setFont(new org.apache.pdfbox.pdmodel.font.PDType1Font(
                                    org.apache.pdfbox.pdmodel.font.Standard14Fonts.FontName.HELVETICA), 10);
                            content.setTextMatrix(kind == 'L'
                                    ? org.apache.pdfbox.util.Matrix.getRotateInstance(Math.PI / 2, 300 + 14 * row, 100)
                                    : org.apache.pdfbox.util.Matrix.getTranslateInstance(50, 700 - 14 * row));
                            content.showText("The quick brown fox jumps over the lazy dog");
                            content.endText();
                        }
                    }
                }
                document.save(out);
                return out.toByteArray();
            }
        }

        @Test
        void 모든_쪽이_글자_레이어면_렌더도_판정도_하지_않고_생략을_로그로_남긴다() throws IOException {
            byte[] bytes = layered("TTTTTTTTT");
            ch.qos.logback.classic.Logger logger = (ch.qos.logback.classic.Logger)
                    org.slf4j.LoggerFactory.getLogger(PdfSlicingService.class);
            ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent> appender =
                    new ch.qos.logback.core.read.ListAppender<>();
            appender.start();
            logger.addAppender(appender);
            PdfSplitPreviewResult result;
            try {
                result = slice(service(bytes), bytes, FileType.PDF);
            } finally {
                logger.detachAppender(appender);
            }

            assertThat(rendered).isEmpty();
            assertThat(rotationsOf(result)).containsOnly(0);
            assertThat(appender.list).extracting(ch.qos.logback.classic.spi.ILoggingEvent::getFormattedMessage)
                    .anyMatch(message -> message.contains("쪽 회전 판정 생략") && message.contains("reason=text-layer")
                            && message.contains("pages=9"));
        }

        @Test
        void 글자_레이어로_누운_쪽은_렌더_판정_없이_글자_방향으로_보정한다() throws IOException {
            byte[] bytes = layered("TLT");

            PdfSplitPreviewResult result = slice(service(bytes), bytes, FileType.PDF);

            assertThat(rendered).isEmpty();
            assertThat(rotationsOf(result)).containsExactly(0, 90, 0);
        }

        @Test
        void 섞인_문서는_글자_레이어가_없는_쪽만_판정한다() throws IOException {
            byte[] bytes = layered("TTSTTTTST");
            verdicts.put(8, "rotated");

            PdfSplitPreviewResult result = slice(service(bytes), bytes, FileType.PDF);

            assertThat(rendered).containsExactly(3, 8);
            assertThat(rotationsOf(result)).containsExactly(0, 0, 0, 0, 0, 0, 0, 90, 0);
        }

        @Test
        void 표본은_글자_레이어가_없는_쪽_사이에서_고른다() throws IOException {
            // 스캔 12쪽(3~14쪽) 중 균등 5쪽 — 스캔 순번 1·4·7·9·12
            byte[] bytes = layered("TT" + "S".repeat(12));

            slice(service(bytes), bytes, FileType.PDF);

            assertThat(rendered).containsExactly(3, 6, 9, 11, 14);
        }

        @Test
        void 표본에_누운_쪽이_있으면_나머지_스캔_쪽만_더_판정한다() throws IOException {
            byte[] bytes = layered("TT" + "S".repeat(12));
            verdicts.put(6, "rotated");

            PdfSplitPreviewResult result = slice(service(bytes), bytes, FileType.PDF);

            assertThat(rendered).containsExactlyInAnyOrderElementsOf(
                    java.util.stream.IntStream.rangeClosed(3, 14).boxed().toList());
            assertThat(rotationsOf(result).get(5)).isEqualTo(90);
        }

        @Test
        void 생략한_문서는_판정_쪽수와_생략_쪽수를_로그로_남긴다() throws IOException {
            byte[] bytes = pages(9);
            ch.qos.logback.classic.Logger logger = (ch.qos.logback.classic.Logger)
                    org.slf4j.LoggerFactory.getLogger(PdfSlicingService.class);
            ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent> appender =
                    new ch.qos.logback.core.read.ListAppender<>();
            appender.start();
            logger.addAppender(appender);
            try {
                slice(service(bytes), bytes, FileType.PDF);
            } finally {
                logger.detachAppender(appender);
            }

            assertThat(appender.list).extracting(ch.qos.logback.classic.spi.ILoggingEvent::getFormattedMessage)
                    .anyMatch(message -> message.contains("쪽 회전 판정 생략") && message.contains("pages=9")
                            && message.contains("judged=5") && message.contains("skipped=4"));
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
                    .slice("m", content, PdfSliceParams.fixedPages(5, 0, 4_718_592L));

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
            assertThatThrownBy(() -> service(new FakePdfSliceStore()).slice("m", content, PdfSliceParams.fixedPages(5, 0, 4_718_592L)))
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
                windows = service.slice("m", content, prepared, PdfSliceParams.fixedPages(5, 0, 4_718_592L));
                pages = service.slice("m", content, prepared, PdfSliceParams.fixedPages(1, 0, 4_718_592L));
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
            service.slice("m", content, PdfSliceParams.fixedPages(5, 0, 4_718_592L));

            // then
            verifyNoInteractions(renderer);
        }
    }
}
