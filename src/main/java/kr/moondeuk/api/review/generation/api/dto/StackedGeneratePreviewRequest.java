package kr.moondeuk.api.review.generation.api.dto;

// DEV-415 적층 실험 요청 — 분할은 헤더 기반 고정이라 파라미터가 없다. 두 필드 모두 필수.
public record StackedGeneratePreviewRequest(
        String fileId,
        String summaryModelId
) {
}
