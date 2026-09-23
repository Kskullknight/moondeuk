package kr.moondeuk.api.review.generation.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.List;

import org.apache.pdfbox.pdmodel.PDDocument;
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
        byte[] bytes = pdfBytes("one", "two", "three");
        FakePdfSliceStore store = new FakePdfSliceStore();
        PdfSlicingService service = new PdfSlicingService(url -> bytes, store, true, 1754, 1169, 0.7f);
        Content content = Content.create("c1", "m", "deck.pdf", FileType.PDF, bytes.length, URL);

        PdfSplitPreviewResult result = service.slice("m", content, PdfSliceParams.byteBudget(4_718_592L, 2));

        assertThat(result.slices()).hasSize(2);
        assertThat(store.manifestOf("m", result.previewId())).hasSize(2);
        assertThat(store.urlOf(result.slices().get(0).s3Key())).contains(result.slices().get(0).s3Key());
    }
}
