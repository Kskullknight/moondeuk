package kr.moondeuk.api.review.generation.api.dto;

// DEV-415 적층 실험 요청 — fileId·summaryModelId 필수. minChars/maxChars/forceMergeChars는
// 청크 크기 실험용 오버라이드(생략 시 서버 기본값) — 의미는 SplitPreviewRequest와 동일.
public record StackedGeneratePreviewRequest(
        String fileId,
        String summaryModelId,
        Integer minChars,
        Integer maxChars,
        Integer forceMergeChars
) {
}
