package kr.moondeuk.api.review.generation.infrastructure.ai.token;

import kr.moondeuk.api.review.generation.exception.TokenCountException;
import software.amazon.awssdk.awscore.exception.AwsServiceException;
import software.amazon.awssdk.core.exception.SdkClientException;
import software.amazon.awssdk.services.bedrockruntime.BedrockRuntimeClient;
import software.amazon.awssdk.services.bedrockruntime.model.ConverseTokensRequest;
import software.amazon.awssdk.services.bedrockruntime.model.CountTokensInput;
import software.amazon.awssdk.services.bedrockruntime.model.CountTokensRequest;
import software.amazon.awssdk.services.bedrockruntime.model.CountTokensResponse;
import software.amazon.awssdk.services.bedrockruntime.model.ResourceNotFoundException;
import software.amazon.awssdk.services.bedrockruntime.model.ValidationException;

// Bedrock CountTokens API 기반 정확 계산 adapter — 실패 시 로컬 근사로 자동 폴백하지 않는다.
// 사용 환경에는 converse와 별개로 bedrock:CountTokens IAM 권한이 필요하다.
// 메시지는 호출자 측에서 그대로 노출될 수 있으므로 AWS 상세 메시지는 담지 않는다(cause로만 보존).
public class BedrockConverseTokenCounter implements ConverseTokenCounter {

    private final BedrockRuntimeClient bedrockClient;

    public BedrockConverseTokenCounter(BedrockRuntimeClient bedrockClient) {
        this.bedrockClient = bedrockClient;
    }

    @Override
    public TokenCountResult count(String modelId, ConverseTokensRequest input) {
        if (modelId == null || modelId.isBlank()) {
            throw new IllegalArgumentException("modelId는 비어 있을 수 없습니다.");
        }
        if (input == null) {
            throw new IllegalArgumentException("input은 null일 수 없습니다.");
        }
        CountTokensResponse response;
        try {
            response = bedrockClient.countTokens(CountTokensRequest.builder()
                    .modelId(modelId)
                    .input(CountTokensInput.fromConverse(input))
                    .build());
        } catch (ValidationException | ResourceNotFoundException e) {
            throw new TokenCountException(TokenCountException.FailureType.UNSUPPORTED_MODEL_OR_INPUT,
                    "토큰 계산을 지원하지 않는 모델이거나 잘못된 입력입니다. (model: " + modelId + ")", e);
        } catch (AwsServiceException | SdkClientException e) {
            throw new TokenCountException(TokenCountException.FailureType.PROVIDER_FAILURE,
                    "Bedrock 토큰 계산 호출에 실패했습니다.", e);
        }
        Integer inputTokens = response.inputTokens();
        if (inputTokens == null || inputTokens < 0) {
            throw new TokenCountException(TokenCountException.FailureType.PROVIDER_FAILURE,
                    "Bedrock 토큰 계산 응답이 비정상입니다. (inputTokens: " + inputTokens + ")");
        }
        return new TokenCountResult(inputTokens);
    }
}
