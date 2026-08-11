package kr.moondeuk.api.review.generation.api.dto;

// 알 수 없는 필드(과거의 strategy/max/min/overlap 등)는 Jackson 기본 동작대로 조용히 무시한다.
public record SplitPreviewRequest(String fileId) {
}
