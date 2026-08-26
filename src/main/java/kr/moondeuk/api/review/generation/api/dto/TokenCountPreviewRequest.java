package kr.moondeuk.api.review.generation.api.dto;

// modelId·userPrompt는 선택 — 생략(null)하면 modelId는 서버 기본 모델을 쓰고 userPrompt는 문서만 계산한다.
// enableCitations(선택, 기본 false): true면 PDF를 Claude 비주얼 모드(citations 활성) 기준으로 계산한다.
public record TokenCountPreviewRequest(String fileId, String modelId, String userPrompt,
                                       Boolean enableCitations) {
}
