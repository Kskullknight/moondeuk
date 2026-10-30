package kr.moondeuk.api.credit.application;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

// 토큰 비례 크레딧 환산(2026-10 개편): 파일당 크레딧 = ⌈LLM 입력 토큰 ÷ tokensPerCredit⌉, 최소 1.
// 과금 토큰은 생성 모델이 아니라 측정 공식(TokenCountPreviewService)의 값이다 — 모델을 바꿔도 요금이
// 흔들리지 않게 환산 비율은 설정으로만 움직인다(1크레딧 = 1만 토큰 = 30원 등가, 기존 파일당 300원의 ×10 전환).
@Component
public class CreditPricing {

    private final int tokensPerCredit;

    public CreditPricing(@Value("${app.credit.tokens-per-credit}") int tokensPerCredit) {
        if (tokensPerCredit <= 0) {
            throw new IllegalArgumentException("app.credit.tokens-per-credit는 1 이상이어야 합니다: " + tokensPerCredit);
        }
        this.tokensPerCredit = tokensPerCredit;
    }

    // 토큰을 아직 못 잰 파일(측정 실패 등)은 최소 1크레딧 — 측정 성공이 과금의 전제라 실제로는 드물다.
    public int creditsFor(Integer inputTokens) {
        if (inputTokens == null || inputTokens <= 0) {
            return 1;
        }
        return Math.max(1, (int) Math.ceil(inputTokens / (double) tokensPerCredit));
    }
}
