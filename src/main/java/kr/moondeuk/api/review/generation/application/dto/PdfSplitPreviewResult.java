package kr.moondeuk.api.review.generation.application.dto;

import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.pdf.PdfSliceArtifact;

import java.util.List;

// PDF 분할 프리뷰 결과 — previewId는 PAGE_PDF 전략에서만 채워진다(S3 파생물 프리픽스 식별자).
public record PdfSplitPreviewResult(String previewId, List<PdfSliceArtifact> slices) {
}
