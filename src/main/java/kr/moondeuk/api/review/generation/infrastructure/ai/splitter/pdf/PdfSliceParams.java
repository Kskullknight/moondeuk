package kr.moondeuk.api.review.generation.infrastructure.ai.splitter.pdf;

// PDF 분할 파라미터 — 기본은 바이트 예산 모드, pagesPerSlice가 오면 고정 페이지 수 모드.
// 두 모드는 동시에 지정할 수 없다(모드 충돌 400). 오버라이드가 없으면 기본값(property)과 조합해 검증한다.
public record PdfSliceParams(long maxSliceBytes, Integer pagesPerSlice) {

    // 상한은 실험용 안전장치 — maxSliceBytes 상한은 Bedrock Converse 문서 한도와 같다.
    static final long MAX_SLICE_BYTES_LIMIT = 4_718_592L;
    static final int PAGES_PER_SLICE_LIMIT = 1_000;

    public static PdfSliceParams of(Long maxSliceBytes, Integer pagesPerSlice, long defaultMaxSliceBytes) {
        if (maxSliceBytes != null && pagesPerSlice != null) {
            throw new IllegalArgumentException(
                    "maxSliceBytes와 pagesPerSlice는 동시에 지정할 수 없습니다 (모드 충돌)");
        }
        long resolvedBudget = maxSliceBytes != null ? maxSliceBytes : defaultMaxSliceBytes;
        if (resolvedBudget < 1) {
            throw new IllegalArgumentException("maxSliceBytes는 1 이상이어야 합니다: " + resolvedBudget);
        }
        if (resolvedBudget > MAX_SLICE_BYTES_LIMIT) {
            throw new IllegalArgumentException(
                    "maxSliceBytes는 %d 이하여야 합니다: %d".formatted(MAX_SLICE_BYTES_LIMIT, resolvedBudget));
        }
        if (pagesPerSlice != null && (pagesPerSlice < 1 || pagesPerSlice > PAGES_PER_SLICE_LIMIT)) {
            throw new IllegalArgumentException(
                    "pagesPerSlice는 1 이상 %d 이하여야 합니다: %d".formatted(PAGES_PER_SLICE_LIMIT, pagesPerSlice));
        }
        return new PdfSliceParams(resolvedBudget, pagesPerSlice);
    }
}
