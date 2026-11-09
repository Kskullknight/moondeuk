package kr.moondeuk.api.review.generation.infrastructure.ai.splitter.pdf;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

class PagePdfSlicerTest {

    private static final String MEMBER_ID = "member-1";
    private static final String PREVIEW_ID = "preview-1";

    private final FakePdfSliceStore store = new FakePdfSliceStore();
    private final PagePdfSlicer slicer = new PagePdfSlicer(store);

    private static PdfSliceParams pageParams(Long maxSliceBytes, Integer pagesPerSlice) {
        return PdfSliceParams.of(maxSliceBytes, pagesPerSlice, 4_718_592L);
    }

    // 검증용 재직렬화 — 구현과 같은 규칙(부분 문서에 원본 페이지 복사 후 저장)으로 크기를 잰다
    private static byte[] serializePages(PDDocument source, int fromIndex, int toIndexInclusive) throws IOException {
        try (PDDocument part = new PDDocument();
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            for (int i = fromIndex; i <= toIndexInclusive; i++) {
                part.importPage(source.getPage(i));
            }
            part.save(out);
            return out.toByteArray();
        }
    }

    private static String textOf(byte[] pdfBytes) throws IOException {
        try (PDDocument document = Loader.loadPDF(pdfBytes)) {
            return new PDFTextStripper().getText(document).strip();
        }
    }

    private static int pageCountOf(byte[] pdfBytes) throws IOException {
        try (PDDocument document = Loader.loadPDF(pdfBytes)) {
            return document.getNumberOfPages();
        }
    }

    @Nested
    class 고정_페이지_모드 {

        @Test
        void 지정한_페이지_수씩_묶고_나머지는_마지막_조각이_된다() throws IOException {
            // given
            try (PDDocument source = PdfFixtures.documentWithPages("one", "two", "three", "four", "five")) {

                // when
                List<PdfSliceArtifact> slices = slicer.slice(source, pageParams(null, 2), MEMBER_ID, PREVIEW_ID);

                // then
                assertThat(slices).hasSize(3);
                assertThat(slices.get(0).pageStart()).isEqualTo(1);
                assertThat(slices.get(0).pageEnd()).isEqualTo(2);
                assertThat(slices.get(1).pageStart()).isEqualTo(3);
                assertThat(slices.get(2).pageStart()).isEqualTo(5);
                assertThat(slices.get(2).pageEnd()).isEqualTo(5);
            }
        }

        @Test
        void 저장된_슬라이스를_다시_열면_페이지_수와_텍스트가_일치한다() throws IOException {
            // given
            try (PDDocument source = PdfFixtures.documentWithPages("one", "two", "three")) {

                // when
                List<PdfSliceArtifact> slices = slicer.slice(source, pageParams(null, 2), MEMBER_ID, PREVIEW_ID);

                // then — 파생 PDF가 실제로 다시 열리는지가 이 전략의 핵심 계약이다
                byte[] first = store.slices.get(slices.get(0).s3Key());
                byte[] second = store.slices.get(slices.get(1).s3Key());
                assertThat(pageCountOf(first)).isEqualTo(2);
                assertThat(pageCountOf(second)).isEqualTo(1);
                assertThat(textOf(first)).contains("one").contains("two");
                assertThat(textOf(second)).isEqualTo("three");
            }
        }

        @Test
        void 슬라이스_키와_크기_텍스트_메타가_채워진다() throws IOException {
            // given
            try (PDDocument source = PdfFixtures.documentWithPages("hello page", "second")) {

                // when
                List<PdfSliceArtifact> slices = slicer.slice(source, pageParams(null, 2), MEMBER_ID, PREVIEW_ID);

                // then
                PdfSliceArtifact slice = slices.get(0);
                assertThat(slice.s3Key())
                        .isEqualTo("member/member-1/chunkingfile/preview-1/slice-1.pdf");
                assertThat(slice.pdfByteSize()).isEqualTo((long) store.slices.get(slice.s3Key()).length);
                assertThat(slice.previewText()).contains("hello page").contains("second");
            }
        }

        @Test
        void 겹침이_있으면_다음_창이_이전_창_마지막_페이지부터_시작한다() throws IOException {
            FakePdfSliceStore store = new FakePdfSliceStore();
            try (PDDocument source = PdfFixtures.documentWithPages("1", "2", "3", "4", "5", "6", "7", "8", "9")) {
                List<PdfSliceArtifact> slices = new PagePdfSlicer(store)
                        .slice(source, PdfSliceParams.fixedPages(5, 1, 4_718_592L), MEMBER_ID, PREVIEW_ID);

                assertThat(slices).extracting(PdfSliceArtifact::pageStart, PdfSliceArtifact::pageEnd)
                        .containsExactly(tuple(1, 5), tuple(5, 9));
            }
        }

        @Test
        void 겹침으로_마지막_창이_이전_창에_완전히_포함되면_만들지_않는다() throws IOException {
            FakePdfSliceStore store = new FakePdfSliceStore();
            try (PDDocument source = PdfFixtures.documentWithPages("1", "2", "3", "4", "5")) {
                List<PdfSliceArtifact> slices = new PagePdfSlicer(store)
                        .slice(source, PdfSliceParams.fixedPages(5, 1, 4_718_592L), MEMBER_ID, PREVIEW_ID);

                assertThat(slices).extracting(PdfSliceArtifact::pageStart, PdfSliceArtifact::pageEnd)
                        .containsExactly(tuple(1, 5));
            }
        }

        @Test
        void 마지막_창이_짧아도_이전_창에_완전히_포함되지_않으면_만들어진다() throws IOException {
            FakePdfSliceStore store = new FakePdfSliceStore();
            try (PDDocument source = PdfFixtures.documentWithPages("1", "2", "3", "4", "5", "6")) {
                List<PdfSliceArtifact> slices = new PagePdfSlicer(store)
                        .slice(source, PdfSliceParams.fixedPages(5, 1, 4_718_592L), MEMBER_ID, PREVIEW_ID);

                assertThat(slices).extracting(PdfSliceArtifact::pageStart, PdfSliceArtifact::pageEnd)
                        .containsExactly(tuple(1, 5), tuple(5, 6));
            }
        }
    }

    @Nested
    class 예산_그리디_모드 {

        @Test
        void 예산이_충분하면_전체가_한_슬라이스가_된다() throws IOException {
            // given
            try (PDDocument source = PdfFixtures.documentWithPages("one", "two", "three")) {

                // when — 기본 예산(4.5MB)은 작은 테스트 PDF보다 훨씬 크다
                List<PdfSliceArtifact> slices = slicer.slice(source, pageParams(null, null), MEMBER_ID, PREVIEW_ID);

                // then
                assertThat(slices).hasSize(1);
                assertThat(slices.get(0).pageStart()).isEqualTo(1);
                assertThat(slices.get(0).pageEnd()).isEqualTo(3);
                assertThat(pageCountOf(store.slices.get(slices.get(0).s3Key()))).isEqualTo(3);
            }
        }

        @Test
        void 예산을_넘기_직전까지_페이지를_채우고_다음_슬라이스를_시작한다() throws IOException {
            // given
            try (PDDocument source = PdfFixtures.documentWithPages("one", "two", "three")) {
                // 앞 두 페이지의 직렬화 크기를 예산으로 주면 세 번째 페이지부터 새 슬라이스다
                long budget = serializePages(source, 0, 1).length;

                // when
                List<PdfSliceArtifact> slices = slicer.slice(source, pageParams(budget, null), MEMBER_ID, PREVIEW_ID);

                // then
                assertThat(slices).hasSize(2);
                assertThat(slices.get(0).pageStart()).isEqualTo(1);
                assertThat(slices.get(0).pageEnd()).isEqualTo(2);
                assertThat(slices.get(0).pdfByteSize()).isLessThanOrEqualTo(budget);
                assertThat(slices.get(1).pageStart()).isEqualTo(3);
                assertThat(slices.get(1).pageEnd()).isEqualTo(3);
            }
        }

        @Test
        void 단독으로_예산을_넘는_페이지도_한_슬라이스로_관대하게_통과한다() throws IOException {
            // given
            try (PDDocument source = PdfFixtures.documentWithPages("one", "two", "three")) {

                // when — 예산 1바이트: 어떤 페이지도 예산을 지킬 수 없지만 에러 없이 단독 슬라이스가 된다
                List<PdfSliceArtifact> slices = slicer.slice(source, pageParams(1L, null), MEMBER_ID, PREVIEW_ID);

                // then — 초과 사실은 pdfByteSize로 드러난다
                assertThat(slices).hasSize(3);
                assertThat(slices).allSatisfy(slice -> {
                    assertThat(slice.pageStart()).isEqualTo(slice.pageEnd());
                    assertThat(slice.pdfByteSize()).isGreaterThan(1L);
                });
            }
        }

        @Test
        void 바이트_예산이_남아도_페이지_상한에_닿으면_슬라이스를_닫는다() throws IOException {
            FakePdfSliceStore store = new FakePdfSliceStore();
            try (PDDocument source = PdfFixtures.documentWithPages("one", "two", "three", "four", "five")) {
                List<PdfSliceArtifact> slices = new PagePdfSlicer(store)
                        .slice(source, PdfSliceParams.byteBudget(4_718_592L, 2), MEMBER_ID, PREVIEW_ID);

                assertThat(slices).extracting(PdfSliceArtifact::pageStart, PdfSliceArtifact::pageEnd)
                        .containsExactly(tuple(1, 2), tuple(3, 4), tuple(5, 5));
            }
        }
    }

    @Nested
    class 예산_초과_다운샘플 {

        private final PdfSliceRasterizer rasterizer = new PdfSliceRasterizer(800, 500, 0.7f);

        @Test
        void 고정_페이지_모드에서_예산을_넘는_슬라이스는_다운샘플해_저장한다() throws IOException {
            // given — 노이즈 이미지 3 페이지: 2 페이지 창은 예산(4.5MB)을 넘고 마지막 1 페이지 창은 넘지 않는다
            FakePdfSliceStore store = new FakePdfSliceStore();
            try (PDDocument source = PdfFixtures.documentWithImagePages(3, 1000, 1400)) {
                long window = serializePages(source, 0, 1).length;
                long single = serializePages(source, 2, 2).length;
                assertThat(window).isGreaterThan(4_718_592L);
                assertThat(single).isLessThan(4_718_592L);

                // when
                List<PdfSliceArtifact> slices = new PagePdfSlicer(store, rasterizer)
                        .slice(source, PdfSliceParams.fixedPages(2, 0, 4_718_592L), MEMBER_ID, PREVIEW_ID);

                // then — 초과 창만 줄어들고, 저장 바이트와 pdfByteSize 가 일치하며 페이지 수는 유지된다
                assertThat(slices).hasSize(2);
                PdfSliceArtifact first = slices.get(0);
                byte[] firstBytes = store.slices.get(first.s3Key());
                assertThat(first.pdfByteSize()).isEqualTo((long) firstBytes.length).isLessThan(window);
                assertThat(pageCountOf(firstBytes)).isEqualTo(2);
                PdfSliceArtifact last = slices.get(1);
                assertThat(last.pdfByteSize()).isEqualTo(single);
            }
        }

        @Test
        void 바이트_예산_모드에서_단독_초과_페이지도_다운샘플한다() throws IOException {
            FakePdfSliceStore store = new FakePdfSliceStore();
            try (PDDocument source = PdfFixtures.documentWithImagePages(1, 1000, 1400)) {
                long original = serializePages(source, 0, 0).length;
                long budget = original / 2;

                List<PdfSliceArtifact> slices = new PagePdfSlicer(store, rasterizer)
                        .slice(source, PdfSliceParams.byteBudget(budget, 40), MEMBER_ID, PREVIEW_ID);

                assertThat(slices).hasSize(1);
                assertThat(slices.get(0).pdfByteSize()).isLessThanOrEqualTo(budget);
            }
        }

        @Test
        void 래스터라이저가_없으면_초과_바이트를_그대로_둔다() throws IOException {
            FakePdfSliceStore store = new FakePdfSliceStore();
            try (PDDocument source = PdfFixtures.documentWithImagePages(1, 1000, 1400)) {
                long original = serializePages(source, 0, 0).length;

                List<PdfSliceArtifact> slices = new PagePdfSlicer(store)
                        .slice(source, PdfSliceParams.byteBudget(original / 2, 40), MEMBER_ID, PREVIEW_ID);

                assertThat(slices.get(0).pdfByteSize()).isEqualTo(original);
            }
        }
    }

    @Nested
    class manifest_기록 {

        @Test
        void 확정된_슬라이스_목록으로_manifest를_한_번_기록한다() throws IOException {
            // given
            try (PDDocument source = PdfFixtures.documentWithPages("one", "two")) {

                // when
                List<PdfSliceArtifact> slices = slicer.slice(source, pageParams(null, 1), MEMBER_ID, PREVIEW_ID);

                // then
                assertThat(store.manifestCount).isEqualTo(1);
                assertThat(store.manifestSlices).isEqualTo(slices);
                assertThat(store.manifestMemberId).isEqualTo(MEMBER_ID);
                assertThat(store.manifestPreviewId).isEqualTo(PREVIEW_ID);
            }
        }
    }

    // DEV-702: 창을 확정하는 대로 넘긴다 — 큐 경로가 마지막 창을 자르기 전에 앞 창부터 전사를 시작한다
    @Nested
    class 창마다_넘기기 {

        @Test
        void 확정한_창을_순서대로_바로_넘기고_다음_창은_그_뒤에_자른다() throws IOException {
            // given — 넘길 때마다 그때까지 저장된 창 수를 남긴다
            List<Integer> storedWhenReceived = new ArrayList<>();
            List<PdfSliceArtifact> received = new ArrayList<>();
            try (PDDocument source = PdfFixtures.documentWithPages("one", "two", "three", "four", "five")) {

                // when
                List<PdfSliceArtifact> slices = slicer.slice(source, pageParams(null, 2), MEMBER_ID, PREVIEW_ID,
                        slice -> {
                            received.add(slice);
                            storedWhenReceived.add(store.slices.size());
                        });

                // then
                assertThat(received).isEqualTo(slices);
                assertThat(received).extracting(PdfSliceArtifact::pageStart).containsExactly(1, 3, 5);
                assertThat(storedWhenReceived).containsExactly(1, 2, 3);
            }
        }

        @Test
        void 바이트_예산_모드도_창마다_넘긴다() throws IOException {
            List<PdfSliceArtifact> received = new ArrayList<>();
            try (PDDocument source = PdfFixtures.documentWithPages("one", "two", "three")) {

                List<PdfSliceArtifact> slices = slicer.slice(source, PdfSliceParams.byteBudget(4_718_592L, 1),
                        MEMBER_ID, PREVIEW_ID, received::add);

                assertThat(received).hasSize(3).isEqualTo(slices);
            }
        }
    }

    // 바이트를 보관해 재로드 검증에 쓰는 fake — 프로덕션 키 규칙을 그대로 흉내 낸다
    static class FakePdfSliceStore implements PdfSliceStore {

        final Map<String, byte[]> slices = new LinkedHashMap<>();
        List<PdfSliceArtifact> manifestSlices;
        String manifestMemberId;
        String manifestPreviewId;
        int manifestCount = 0;

        @Override
        public String storeSlice(String memberId, String previewId, int sliceIndex, byte[] pdfBytes) {
            String key = "member/%s/chunkingfile/%s/slice-%d.pdf".formatted(memberId, previewId, sliceIndex);
            slices.put(key, pdfBytes.clone());
            return key;
        }

        @Override
        public void storeManifest(String memberId, String previewId, List<PdfSliceArtifact> sliceList) {
            manifestCount++;
            manifestMemberId = memberId;
            manifestPreviewId = previewId;
            manifestSlices = new ArrayList<>(sliceList);
        }

        @Override
        public String urlOf(String s3Key) {
            return "https://test-bucket.s3.us-east-1.amazonaws.com/" + s3Key;
        }
    }
}
