package kr.moondeuk.api.review.generation.api.dto;

// PDF 분할 프리뷰 요청(DEV-423) — 기본은 바이트 예산 모드(maxSliceBytes, 생략 시 서버 기본 4718592),
// pagesPerSlice를 주면 고정 페이지 수 모드. 두 값의 동시 지정은 400(모드 충돌).
public record PdfSplitPreviewRequest(String fileId, Long maxSliceBytes, Integer pagesPerSlice) {
}
