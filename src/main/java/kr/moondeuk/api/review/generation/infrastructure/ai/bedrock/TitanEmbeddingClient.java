package kr.moondeuk.api.review.generation.infrastructure.ai.bedrock;

import java.util.concurrent.TimeUnit;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import kr.moondeuk.api.review.generation.exception.BedrockApiException;
import kr.moondeuk.api.review.generation.infrastructure.ai.EmbeddingConcurrencyLimiter;
import kr.moondeuk.api.review.generation.infrastructure.ai.EmbeddingClient;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.task.TaskExecutor;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.awscore.exception.AwsServiceException;
import software.amazon.awssdk.core.SdkBytes;
import software.amazon.awssdk.core.exception.SdkClientException;
import software.amazon.awssdk.services.bedrockruntime.BedrockRuntimeClient;
import software.amazon.awssdk.services.bedrockruntime.model.InvokeModelResponse;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

// DEV-415 적층 실험 — Titan Text Embeddings V2로 세그먼트 경계 판정용 임베딩을 구한다.
// Converse 미지원 모델이라 InvokeModel(JSON body)을 쓴다. normalize=true라 코사인 = 내적.
// app.ai.embedding.provider=bedrock(기본)일 때 뜬다 — openrouter 면 OpenRouterEmbeddingClient 가 대신한다.
@Slf4j
@Component
@ConditionalOnProperty(name = "app.ai.embedding.provider", havingValue = "bedrock", matchIfMissing = true)
public class TitanEmbeddingClient implements EmbeddingClient {

    // Titan V2 입력 한도(8,192토큰) 방어 — 임베딩은 경계 "판정"용이라 앞부분만으로 충분하다.
    // 한국어는 Titan 토크나이저에서 1자 ≈ 1.4토큰(운영 로그 DEV-538: 6,000자 = 8,411토큰)이라
    // 문자 상한을 토큰 최악치(2.0토큰/자) 기준으로 잡는다: 4,000자 × 2.0 = 8,000 < 8,192.
    private static final int MAX_INPUT_CHARS = 4_000;

    private final BedrockRuntimeClient bedrockClient;
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final String modelId;
    private final TaskExecutor executor;
    private final EmbeddingConcurrencyLimiter limiter;
    // 임베딩 리미터 자리 대기 / Titan 호출 자체 (DEV-695)
    private final Timer waitTimer;
    private final Timer callTimer;

    public TitanEmbeddingClient(BedrockRuntimeClient bedrockClient,
                                @Value("${app.ai.bedrock.stacked.embedding-model-id:amazon.titan-embed-text-v2:0}")
                                String modelId,
                                @Qualifier("virtualTaskExecutor") TaskExecutor executor,
                                EmbeddingConcurrencyLimiter limiter, MeterRegistry meterRegistry) {
        this.bedrockClient = bedrockClient;
        this.modelId = modelId;
        this.executor = executor;
        this.limiter = limiter;
        this.waitTimer = Timer.builder("quiz.generation.embedding").tag("part", "wait")
                .description("임베딩 요청이 임베딩 리미터 자리를 얻기까지").register(meterRegistry);
        this.callTimer = Timer.builder("quiz.generation.embedding").tag("part", "call")
                .description("Titan 임베딩 호출 자체").register(meterRegistry);
    }

    // Titan은 배치 API가 없어 요청을 병렬로 낸다 (DEV-441). 각 청크가 독립이라 순서 의존이 없고, 결과는 입력 순서로 모은다.
    // 하나라도 실패하면 그 원인 예외를 그대로 던진다 — 나머지 요청은 취소하지 않는다 (짧은 호출이라 비용이 미미).
    // 동시 호출 수는 EmbeddingConcurrencyLimiter(임베딩 전용, DEV-695)가 제한한다 (연결 풀 고갈 방지). LLM 리미터와 줄을 나눠 쓴다.
    @Override
    public List<float[]> embedAll(List<String> texts) {
        List<CompletableFuture<float[]>> futures = texts.stream()
                .map(text -> CompletableFuture.supplyAsync(() -> timedEmbed(text), executor))
                .toList();
        try {
            return futures.stream().map(CompletableFuture::join).toList();
        } catch (CompletionException e) {
            if (e.getCause() instanceof RuntimeException cause) {
                throw cause;
            }
            throw e;
        }
    }

    private float[] timedEmbed(String text) {
        long queued = System.nanoTime();
        return limiter.run(() -> {
            long started = System.nanoTime();
            waitTimer.record(started - queued, TimeUnit.NANOSECONDS);
            try {
                return embed(text);
            } finally {
                callTimer.record(System.nanoTime() - started, TimeUnit.NANOSECONDS);
            }
        });
    }

    // Titan 입력 한도(8,192토큰)를 문자 상한으로 방어한다. 한국어는 Titan 토크나이저에서 1자가 1토큰을
    // 넘을 수 있어(운영 로그 DEV-538: 6,000자 섹션 = 8,411토큰 ≈ 1.4토큰/자) 문자 상한을 토큰 최악치로 잡는다.
    static String capForTitanInput(String text) {
        return text.length() > MAX_INPUT_CHARS ? text.substring(0, MAX_INPUT_CHARS) : text;
    }

    @Override
    public float[] embed(String text) {
        String input = capForTitanInput(text);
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
