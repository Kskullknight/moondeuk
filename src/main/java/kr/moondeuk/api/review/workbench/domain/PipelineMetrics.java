package kr.moondeuk.api.review.workbench.domain;

// 파이프라인 간 비교용 공통 지표 — 같은 함수(WorkbenchMetrics)로 계산해 공정하다.
// positionDeciles: 문서 위치 10분위별 문항 수(길이 10). 출처를 모르는 파이프라인(v4)은 null.
// duplicatePairs: 질문 임베딩 코사인이 임계 이상인 문항 쌍 수. duplicateRate = pairs / C(n,2).
public record PipelineMetrics(
        int quizCount,
        int[] positionDeciles,
        int duplicatePairs,
        double duplicateRate,
        int estimatedTokens,
        long durationMs
) {
}
