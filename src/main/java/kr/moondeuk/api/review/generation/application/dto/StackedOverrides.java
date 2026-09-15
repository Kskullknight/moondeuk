package kr.moondeuk.api.review.generation.application.dto;

// 적층(Refine) 실행 단위 오버라이드 — 워크벤치(DEV-442)가 요청 예산·경계 파라미터를 프로퍼티 대신 쓰게 한다.
// null 필드는 서비스 프로퍼티 기본값.
public record StackedOverrides(Integer totalBudget, Double boundaryAlpha, Integer minSegmentChunks) {

    public static final StackedOverrides NONE = new StackedOverrides(null, null, null);
}
