package kr.moondeuk.api.review.generation.infrastructure.ai.token;

// LLM 입력 토큰 계산 결과 — inputTokens는 계산된 입력 토큰 수.
public record TokenCountResult(int inputTokens) {

    public TokenCountResult {
        if (inputTokens < 0) {
            throw new IllegalArgumentException("입력 토큰 수는 음수일 수 없습니다: " + inputTokens);
        }
    }
}
