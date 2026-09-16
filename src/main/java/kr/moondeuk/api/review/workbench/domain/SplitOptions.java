package kr.moondeuk.api.review.workbench.domain;

// 실행 단위 청킹 오버라이드 — 모든 파이프라인이 공유하는 분할에 적용(null 필드는 프로덕션 기본값).
// 검증은 병합 전략 생성자(0 < min ≤ max, 0 ≤ force ≤ min)가 담당한다.
public record SplitOptions(Integer minChars, Integer maxChars, Integer forceMergeChars) {
}
