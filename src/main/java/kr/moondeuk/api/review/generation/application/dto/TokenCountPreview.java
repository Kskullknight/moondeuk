package kr.moondeuk.api.review.generation.application.dto;

// 토큰 계산 미리보기 결과 — 실제 계산에 사용한 모델 ID와 텍스트/이미지로 구분된 입력 토큰 수.
public record TokenCountPreview(String modelId, int textTokens, int imageTokens) {

    public int totalTokens() {
        return textTokens + imageTokens;
    }
}
