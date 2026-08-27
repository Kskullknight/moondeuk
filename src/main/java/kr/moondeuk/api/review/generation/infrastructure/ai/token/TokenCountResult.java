package kr.moondeuk.api.review.generation.infrastructure.ai.token;

// 토큰 계산 미리보기 결과 — textTokens는 텍스트 성분(role·문서 이름·본문·userPrompt), imageTokens는
// 이미지 블록(28px 패치식)과 PDF 페이지(티어 상한) 추정치의 합. 합계는 호출자(TokenCountPreview)가 낸다.
public record TokenCountResult(int textTokens, int imageTokens) {
}
