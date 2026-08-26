package kr.moondeuk.api.review.workbench.domain;

import java.util.List;

// LangSmith에서 불러온 파이프라인별 실사용량·비용. costUsd는 LangSmith 가격표로 계산된 값의 합.
// unpricedModels: 가격표에 매칭되지 않아 비용이 0/없음으로 온 모델 — 합계가 과소일 수 있음을 알린다.
public record PipelineCost(
        int llmCalls,
        long promptTokens,
        long completionTokens,
        double costUsd,
        Double costPerQuizUsd,
        List<String> unpricedModels
) {
}
