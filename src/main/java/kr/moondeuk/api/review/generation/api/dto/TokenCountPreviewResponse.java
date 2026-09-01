package kr.moondeuk.api.review.generation.api.dto;

import kr.moondeuk.api.review.generation.application.dto.TokenCountPreview;

// inputTokens는 총합(텍스트+이미지) — 기존 필드를 유지하고 구분 값을 함께 노출한다.
public record TokenCountPreviewResponse(String modelId, int inputTokens, int textTokens, int imageTokens) {

    public static TokenCountPreviewResponse from(TokenCountPreview preview) {
        return new TokenCountPreviewResponse(
                preview.modelId(), preview.totalTokens(), preview.textTokens(), preview.imageTokens());
    }
}
