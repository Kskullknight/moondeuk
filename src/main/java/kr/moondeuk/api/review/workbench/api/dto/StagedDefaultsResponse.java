package kr.moondeuk.api.review.workbench.api.dto;

import java.util.List;
import java.util.Map;

import kr.moondeuk.api.review.generation.application.staged.StagedModels;
import kr.moondeuk.api.review.generation.application.staged.StagedOptions;
import kr.moondeuk.api.review.generation.application.staged.StagedPrompts;

// 단계 파이프라인 기본값 — 콘솔이 textarea·입력란 초기값으로 쓴다. placeholders 는 프롬프트 키 → 치환되는 자리표시자 목록
public record StagedDefaultsResponse(
        StagedPrompts prompts,
        Map<String, List<String>> placeholders,
        StagedOptions options,
        StagedModels models
) {
}
