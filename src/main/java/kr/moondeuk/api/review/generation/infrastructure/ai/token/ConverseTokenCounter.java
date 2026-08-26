package kr.moondeuk.api.review.generation.infrastructure.ai.token;

import software.amazon.awssdk.services.bedrockruntime.model.ConverseTokensRequest;

// Bedrock Converse 요청의 입력 토큰 수를 사전 계산하는 seam — 이름 그대로 AWS Converse 요청 전용이다.
// S3 참조(s3Location)는 받지 않는다: 호출자가 미리 내려받아 인라인 bytes로 전달하는 것이 계약이다.
// 실패는 TokenCountException(FailureType)으로 구분되며, 구현체는 다른 방식으로 자동 폴백하지 않는다.
public interface ConverseTokenCounter {

    TokenCountResult count(String modelId, ConverseTokensRequest input);
}
