package kr.moondeuk.api.review.generation.application;

import static org.assertj.core.api.Assertions.assertThat;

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
import kr.moondeuk.api.review.generation.application.dto.PdfSplitPreviewResult;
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
}
