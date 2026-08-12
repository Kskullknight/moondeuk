package kr.moondeuk.api.review.generation.api.dto;

// DEV-415 적층 실험 raw 요청 — 업로드·파일 조회 없이 원문 마크다운으로 파이프라인을 실행한다
// (테스트 편의용). markdown·summaryModelId 필수, 병합 크기 오버라이드는 생략 시 서버 기본값.
public record RawStackedGeneratePreviewRequest(
        String markdown,
        String summaryModelId,
        Integer minChars,
        Integer maxChars,
        Integer forceMergeChars
) {
}
