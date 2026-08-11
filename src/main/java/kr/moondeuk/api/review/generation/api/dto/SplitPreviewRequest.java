package kr.moondeuk.api.review.generation.api.dto;

// 알 수 없는 필드(과거의 strategy/max/min/overlap 등)는 Jackson 기본 동작대로 조용히 무시한다.
// minChars/maxChars/forceMergeChars는 병합 기준(문자 수) 실험용 오버라이드 — 레거시 min/max(토큰 단위)와
// 이름을 겹치지 않게 했고, 생략(null)하면 서버 기본값을 쓴다. forceMergeChars는 0 이상 minChars 이하여야
// 하므로 minChars를 기본값(100) 아래로 낮출 때는 함께 지정해야 한다(0 = 강제 병합 끔).
public record SplitPreviewRequest(String fileId, Integer minChars, Integer maxChars, Integer forceMergeChars) {
}
