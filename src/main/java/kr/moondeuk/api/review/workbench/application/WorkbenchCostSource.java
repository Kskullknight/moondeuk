package kr.moondeuk.api.review.workbench.application;

import kr.moondeuk.api.review.workbench.domain.TracedLlmCall;

import java.util.List;

// 실행별 LLM 호출 실사용량·비용의 출처 (구현: LangSmith). 트레이싱이 꺼져 있으면 IllegalStateException.
public interface WorkbenchCostSource {

    List<TracedLlmCall> fetch(String runId);
}
