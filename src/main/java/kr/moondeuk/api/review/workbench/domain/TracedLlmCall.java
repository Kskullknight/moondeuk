package kr.moondeuk.api.review.workbench.domain;

// 트레이싱 백엔드(LangSmith)에 기록된 LLM 호출 1건 — pipeline은 스팬 메타데이터의 workbench_pipeline.
// totalCostUsd가 null이면 가격표 미매칭.
public record TracedLlmCall(String pipeline, String model, long promptTokens, long completionTokens,
                            Double totalCostUsd) {
}
