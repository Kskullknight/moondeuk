package kr.moondeuk.api.review.generation.infrastructure.ai.bedrock;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import kr.moondeuk.api.review.generation.exception.BedrockApiException;
import kr.moondeuk.api.review.generation.infrastructure.ai.EmbeddingClient;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.awscore.exception.AwsServiceException;
import software.amazon.awssdk.core.SdkBytes;
import software.amazon.awssdk.core.exception.SdkClientException;
import software.amazon.awssdk.services.bedrockruntime.BedrockRuntimeClient;
import software.amazon.awssdk.services.bedrockruntime.model.InvokeModelResponse;

// DEV-415 적층 실험 — Titan Text Embeddings V2로 세그먼트 경계 판정용 임베딩을 구한다.
// Converse 미지원 모델이라 InvokeModel(JSON body)을 쓴다. normalize=true라 코사인 = 내적.
@Slf4j
@Component
public class TitanEmbeddingClient implements EmbeddingClient {

    // Titan V2 입력 한도(8,192토큰) 방어 — 임베딩은 경계 "판정"용이라 앞부분만으로 충분하다.
    private static final int MAX_INPUT_CHARS = 15_000;

    private final BedrockRuntimeClient bedrockClient;
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final String modelId;

    public TitanEmbeddingClient(BedrockRuntimeClient bedrockClient,
                                @Value("${app.ai.bedrock.stacked.embedding-model-id:amazon.titan-embed-text-v2:0}")
                                String modelId) {
        this.bedrockClient = bedrockClient;
        this.modelId = modelId;
    }

    @Override
    public float[] embed(String text) {
        String input = text.length() > MAX_INPUT_CHARS ? text.substring(0, MAX_INPUT_CHARS) : text;
        String body;
        try {
            body = objectMapper.writeValueAsString(
                    objectMapper.createObjectNode().put("inputText", input).put("normalize", true));
        } catch (Exception e) {
            throw new IllegalStateException("임베딩 요청 직렬화 실패", e);
        }
        InvokeModelResponse response;
        try {
            response = bedrockClient.invokeModel(request -> request
                    .modelId(modelId)
                    .contentType("application/json")
                    .body(SdkBytes.fromUtf8String(body)));
        } catch (AwsServiceException e) {
            String errorCode = e.awsErrorDetails() != null && e.awsErrorDetails().errorCode() != null
                    ? e.awsErrorDetails().errorCode() : "UNKNOWN";
            log.error("Titan 임베딩 호출 실패 [{} / HTTP {} / model={}]", errorCode, e.statusCode(), modelId, e);
            throw new BedrockApiException(errorCode, e.statusCode(), e);
        } catch (SdkClientException e) {
            log.error("Bedrock 연결 실패: {}", e.getMessage(), e);
            throw new BedrockApiException(e);
        }
        try {
            JsonNode embedding = objectMapper.readTree(response.body().asUtf8String()).get("embedding");
            float[] vector = new float[embedding.size()];
            for (int i = 0; i < vector.length; i++) {
                vector[i] = (float) embedding.get(i).asDouble();
            }
            return vector;
        } catch (Exception e) {
            throw new BedrockApiException("EMBEDDING_PARSE_ERROR", 200, e);
        }
    }
}
