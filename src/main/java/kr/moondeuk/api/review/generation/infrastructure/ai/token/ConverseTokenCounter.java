package kr.moondeuk.api.review.generation.infrastructure.ai.token;

import software.amazon.awssdk.services.bedrockruntime.model.ConverseTokensRequest;

// 토큰 계산 미리보기(POST /api/reviews/token-count-preview)와 LLM 입력 토큰 정책(DEV-447) 공용 —
// 문서 단위 입력 토큰 추정. 입력은 선택적 system 텍스트 블록 + USER 메시지 하나
// (document(MD|PDF, 인라인 bytes) → image(bytes)… → text)로 한정한다.
// 실패는 TokenCountException(FailureType)으로 구분되며, 구현체는 다른 방식으로 자동 폴백하지 않는다.
public interface ConverseTokenCounter {

    TokenCountResult count(String modelId, ConverseTokensRequest input);
}
