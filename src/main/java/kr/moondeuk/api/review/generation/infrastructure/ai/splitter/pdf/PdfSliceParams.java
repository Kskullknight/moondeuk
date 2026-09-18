package kr.moondeuk.api.review.generation.infrastructure.ai.splitter.pdf;

// PDF 분할 파라미터 — 기본은 바이트 예산 모드, pagesPerSlice가 오면 고정 페이지 수 모드(둘 동시 지정은 400).
// maxPagesPerSlice 는 바이트 모드의 보조 상한 — 텍스트 PDF 는 4.5MB 에 수백 페이지가 들어가 모델 페이지 한도·토큰을 넘기므로
// 운영 생성(DEV-422)은 페이지 상한을 함께 건다. 프리뷰(of)는 기존대로 사실상 무제한.
public record PdfSliceParams(long maxSliceBytes, Integer pagesPerSlice, int maxPagesPerSlice, int overlapPages) {

    static final long MAX_SLICE_BYTES_LIMIT = 4_718_592L;
    static final int PAGES_PER_SLICE_LIMIT = 1_000;

    public static PdfSliceParams of(Long maxSliceBytes, Integer pagesPerSlice, long defaultMaxSliceBytes) {
        if (maxSliceBytes != null && pagesPerSlice != null) {
            throw new IllegalArgumentException(
                    "maxSliceBytes와 pagesPerSlice는 동시에 지정할 수 없습니다 (모드 충돌)");
        }
        long resolvedBudget = maxSliceBytes != null ? maxSliceBytes : defaultMaxSliceBytes;
        validateBudget(resolvedBudget);
        if (pagesPerSlice != null && (pagesPerSlice < 1 || pagesPerSlice > PAGES_PER_SLICE_LIMIT)) {
            throw new IllegalArgumentException(
                    "pagesPerSlice는 1 이상 %d 이하여야 합니다: %d".formatted(PAGES_PER_SLICE_LIMIT, pagesPerSlice));
        }
        return new PdfSliceParams(resolvedBudget, pagesPerSlice, PAGES_PER_SLICE_LIMIT, 0);
    }

    // 운영 생성용 — 바이트 예산 + 페이지 상한
    public static PdfSliceParams byteBudget(long maxSliceBytes, int maxPagesPerSlice) {
        validateBudget(maxSliceBytes);
        if (maxPagesPerSlice < 1 || maxPagesPerSlice > PAGES_PER_SLICE_LIMIT) {
            throw new IllegalArgumentException(
                    "maxPagesPerSlice는 1 이상 %d 이하여야 합니다: %d".formatted(PAGES_PER_SLICE_LIMIT, maxPagesPerSlice));
        }
        return new PdfSliceParams(maxSliceBytes, null, maxPagesPerSlice, 0);
    }

    // 운영 텍스트 변환용(DEV-422) — 고정 페이지 창 + 인접 창 겹침. 겹친 페이지는 다음 창의 문맥이 된다
    public static PdfSliceParams fixedPages(int pagesPerSlice, int overlapPages) {
        if (pagesPerSlice < 1 || pagesPerSlice > PAGES_PER_SLICE_LIMIT) {
            throw new IllegalArgumentException(
                    "pagesPerSlice는 1 이상 %d 이하여야 합니다: %d".formatted(PAGES_PER_SLICE_LIMIT, pagesPerSlice));
        }
        if (overlapPages < 0 || overlapPages >= pagesPerSlice) {
            throw new IllegalArgumentException(
                    "overlapPages는 0 이상 pagesPerSlice 미만이어야 합니다: overlap=%d, pages=%d"
                            .formatted(overlapPages, pagesPerSlice));
        }
        return new PdfSliceParams(MAX_SLICE_BYTES_LIMIT, pagesPerSlice, PAGES_PER_SLICE_LIMIT, overlapPages);
    }

    private static void validateBudget(long budget) {
        if (budget < 1) {
            throw new IllegalArgumentException("maxSliceBytes는 1 이상이어야 합니다: " + budget);
        }
        if (budget > MAX_SLICE_BYTES_LIMIT) {
            throw new IllegalArgumentException(
                    "maxSliceBytes는 %d 이하여야 합니다: %d".formatted(MAX_SLICE_BYTES_LIMIT, budget));
        }
    }
}
