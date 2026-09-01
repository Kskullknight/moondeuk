package kr.moondeuk.api.review.generation.application.dto;

// 전역 배분 LLM이 매긴 세그먼트 중요도 — segment는 1-base, weight는 0(출제 가치 없음)~10, reason은 한 줄 근거.
// 문항 수는 이 가중치로 코드가 산출한다 (예산 합계를 LLM에 맡기지 않는다 — 실측: 예산 25에 95개 배분).
public record SegmentImportance(int segment, int weight, String reason) {

    public SegmentImportance {
        weight = Math.max(0, Math.min(10, weight));
    }
}
