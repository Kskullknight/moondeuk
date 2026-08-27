package kr.moondeuk.api.review.generation.infrastructure.ai.token;

// LLM 입력 토큰 계산 결과 — textTokens는 텍스트 성분(system·role·문서·추가 필드), imageTokens는
// 이미지 블록(28px 패치식)과 PDF 페이지(티어 상한) 추정치의 합. 총합은 totalTokens().
public record TokenCountResult(int textTokens, int imageTokens) {

    public TokenCountResult {
        if (textTokens < 0) {
            throw new IllegalArgumentException("텍스트 토큰 수는 음수일 수 없습니다: " + textTokens);
        }
        if (imageTokens < 0) {
            throw new IllegalArgumentException("이미지 토큰 수는 음수일 수 없습니다: " + imageTokens);
        }
    }

    public int totalTokens() {
        return textTokens + imageTokens;
    }
}
