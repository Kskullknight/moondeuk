package kr.moondeuk.api.review.generation.infrastructure.ai.splitter.pdf;

// PDF를 나눈 조각의 내부 표현 — Chunk(텍스트 순수)와 별개 타입이다.
// 부분 PDF 바이트는 확정 즉시 저장소로 넘어가고 여기엔 위치(s3Key)와 크기만 남는다(byte[] 미보유).
// pageStart/pageEnd는 1-based 양끝 포함. previewText는 표시용 추출 텍스트(스캔 PDF면 빈 문자열 허용).
public record PdfSliceArtifact(String previewText, int pageStart, int pageEnd,
                               Long pdfByteSize, String s3Key) {

    public PdfSliceArtifact {
        if (previewText == null) {
            throw new IllegalArgumentException("previewText는 null일 수 없습니다 (빈 텍스트는 허용)");
        }
        if (pageStart < 1) {
            throw new IllegalArgumentException("pageStart는 1 이상이어야 합니다: " + pageStart);
        }
        if (pageEnd < pageStart) {
            throw new IllegalArgumentException(
                    "pageEnd(%d)는 pageStart(%d) 이상이어야 합니다".formatted(pageEnd, pageStart));
        }
    }
}
