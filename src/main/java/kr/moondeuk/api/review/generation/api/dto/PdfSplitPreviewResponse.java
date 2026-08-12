package kr.moondeuk.api.review.generation.api.dto;

import kr.moondeuk.api.review.generation.application.dto.PdfSplitPreviewResult;
import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.pdf.PdfSliceArtifact;

import java.nio.charset.StandardCharsets;
import java.util.List;

// textByteSize(previewText UTF-8)와 pdfByteSize(부분 PDF 직렬화 크기)는 의미가 달라 별도 필드다.
// previewId는 S3 파생물 프리픽스(member/{id}/chunkingfile/{previewId}/) 식별자.
public record PdfSplitPreviewResponse(String previewId, List<PdfSliceView> slices) {

    public record PdfSliceView(String previewText, int pageStart, int pageEnd,
                               long textByteSize, long pdfByteSize, String s3Key) {
    }

    public static PdfSplitPreviewResponse from(PdfSplitPreviewResult result) {
        List<PdfSliceView> views = result.slices().stream()
                .map(PdfSplitPreviewResponse::toView)
                .toList();
        return new PdfSplitPreviewResponse(result.previewId(), views);
    }

    private static PdfSliceView toView(PdfSliceArtifact slice) {
        return new PdfSliceView(slice.previewText(), slice.pageStart(), slice.pageEnd(),
                slice.previewText().getBytes(StandardCharsets.UTF_8).length,
                slice.pdfByteSize(), slice.s3Key());
    }
}
