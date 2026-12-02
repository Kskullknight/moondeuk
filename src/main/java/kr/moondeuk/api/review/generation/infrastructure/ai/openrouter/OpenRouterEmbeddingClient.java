package kr.moondeuk.api.review.generation.infrastructure.ai.openrouter;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeUnit;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import kr.moondeuk.api.review.generation.exception.OpenRouterApiException;
import kr.moondeuk.api.review.generation.infrastructure.ai.EmbeddingClient;
import kr.moondeuk.api.review.generation.infrastructure.ai.EmbeddingConcurrencyLimiter;
import kr.moondeuk.api.review.generation.infrastructure.ai.GenerationRetry;
import kr.moondeuk.api.review.generation.infrastructure.ai.RetryAfterHeader;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.task.TaskExecutor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

// OpenRouter 임베딩(POST /embeddings, OpenAI 호환) — app.ai.embedding.provider=openrouter 일 때 TitanEmbeddingClient 를 대신한다.
// 옮긴 이유(2026-12): 새 AWS 계정의 Titan 호출 한도가 리전마다 분당 600건(기본 6,000, 조정 불가)인데 Titan 은 묶음 API 가 없어
// 문장마다 한 번씩 부른다 — 40쪽 PDF 하나가 분당 1,200건을 내 429 로 생성이 실패했다. 이 API 는 한 요청에 문장을 배열로 실어
// 같은 파일이 12건으로 끝난다(실측: 100문장 묶음 4~5초, 분당 7,400건까지 429 없음).
// 모델은 text-embedding-3-large — 같은 문서를 Titan·small·large 로 끝까지 생성해 비교했을 때 연습문제 구간을 본문과 따로 묶는
// 경향이 Titan 과 같았다(small 은 본문에 섞었다). 문항 수·근거 일치율 차이는 같은 설정 재실행의 흔들림 안이었다.
// 벡터는 저장하지 않고 문장 경계 판정에만 쓰며, 경계는 문서 안 거리 분포의 백분위로 정하므로 모델이 바뀌어도 기준이 따라 움직인다.
@Slf4j
@Component
@ConditionalOnProperty(name = "app.ai.embedding.provider", havingValue = "openrouter")
public class OpenRouterEmbeddingClient implements EmbeddingClient {

    // 입력 하나의 문자 상한 — text-embedding-3 계열 입력 한도(8,192토큰)를 토큰 최악치(2토큰/자)로 방어. Titan 과 같은 값.
    // 임베딩은 경계 "판정"용이라 앞부분만으로 충분하다.
    static final int MAX_INPUT_CHARS = 4_000;
    // 한 요청의 문자 합 상한 — OpenAI 임베딩은 요청당 토큰 합 30만이 한도다. 긴 문단이 몰려도 넘지 않게 문자 합으로 묶음을 끊는다
    // (10만 자 × 2토큰/자 = 20만 토큰).
    static final int MAX_BATCH_CHARS = 100_000;

    private final RestClient restClient;
    private final OpenRouterProperties properties;
    private final String modelId;
    private final int batchSize;
    private final int dimensions;
    private final TaskExecutor executor;
    private final EmbeddingConcurrencyLimiter limiter;
    private final GenerationRetry retry;
    private static final JsonFactory JSON_FACTORY = new JsonFactory();

    private final ObjectMapper objectMapper = new ObjectMapper();
    // 임베딩 리미터 자리 대기 / 호출 자체 — Titan 과 같은 지표 이름(둘 중 하나만 빈으로 뜬다)
    private final Timer waitTimer;
    private final Timer callTimer;

    public OpenRouterEmbeddingClient(@Qualifier("openRouterEmbeddingRestClient") RestClient restClient,
                                     OpenRouterProperties properties,
                                     @Value("${app.ai.embedding.openrouter.model-id:openai/text-embedding-3-large}")
                                     String modelId,
                                     @Value("${app.ai.embedding.openrouter.batch-size:100}") int batchSize,
                                     @Value("${app.ai.embedding.openrouter.dimensions:0}") int dimensions,
                                     @Value("${app.ai.llm.max-concurrency:8}") int llmMaxConcurrency,
                                     @Qualifier("virtualTaskExecutor") TaskExecutor executor,
                                     EmbeddingConcurrencyLimiter limiter, GenerationRetry retry,
                                     MeterRegistry meterRegistry) {
        // 키 없이 뜨면 모든 생성이 청킹에서 실패한다 — 기동을 거부해 배포가 전환되지 않게 한다(OpenRouterModelKeyCheck 와 같은 규칙)
        if (!properties.isConfigured()) {
            throw new IllegalStateException(
                    "임베딩 provider 가 openrouter 인데 OPENROUTER_API_KEY 가 비어 있어 기동을 거부합니다");
        }
        if (batchSize < 1) {
            throw new IllegalArgumentException("app.ai.embedding.openrouter.batch-size 는 1 이상이어야 합니다: " + batchSize);
        }
        if (dimensions < 0) {
            throw new IllegalArgumentException("app.ai.embedding.openrouter.dimensions 는 0 이상이어야 합니다: " + dimensions);
        }
        // LLM 호출과 같은 커넥션 풀을 쓴다 — 풀이 두 상한의 합보다 작으면 초과분이 풀 대기(연결 타임아웃)로 실패한다
        if (properties.maxConnections() < llmMaxConcurrency + limiter.max()) {
            log.warn("OpenRouter 커넥션 풀({})이 LLM 상한({}) + 임베딩 상한({})보다 작습니다 — OPENROUTER_MAX_CONNECTIONS 를 올리거나 "
                    + "EMBEDDING_MAX_CONCURRENCY 를 낮추세요", properties.maxConnections(), llmMaxConcurrency, limiter.max());
        }
        this.restClient = restClient;
        this.properties = properties;
        this.modelId = modelId.strip();
        this.batchSize = batchSize;
        this.dimensions = dimensions;
        this.executor = executor;
        this.limiter = limiter;
        this.retry = retry;
        this.waitTimer = Timer.builder("quiz.generation.embedding").tag("part", "wait")
                .description("임베딩 요청이 임베딩 리미터 자리를 얻기까지").register(meterRegistry);
        this.callTimer = Timer.builder("quiz.generation.embedding").tag("part", "call")
                .description("임베딩 호출 자체(묶음 한 건, 재시도 포함)").register(meterRegistry);
    }

    @Override
    public float[] embed(String text) {
        return embedAll(List.of(text)).get(0);
    }

    // 입력을 묶음으로 나눠 병렬로 보내고 입력 순서대로 모은다. 묶음 하나가 끝내 실패하면 그 원인 예외를 그대로 던진다.
    // 동시 묶음 수는 EmbeddingConcurrencyLimiter 가 제한한다 — 실측상 8을 넘기면 처리량은 그대로고 응답만 늦어진다.
    @Override
    public List<float[]> embedAll(List<String> texts) {
        if (texts.isEmpty()) {
            return List.of();
        }
        List<CompletableFuture<List<float[]>>> futures = batches(texts, batchSize).stream()
                .map(batch -> CompletableFuture.supplyAsync(() -> timedBatch(batch), executor))
                .toList();
        try {
            List<float[]> vectors = new ArrayList<>(texts.size());
            futures.forEach(future -> vectors.addAll(future.join()));
            return vectors;
        } catch (CompletionException e) {
            if (e.getCause() instanceof RuntimeException cause) {
                throw cause;
            }
            throw e;
        }
    }

    // 입력 수(batchSize)와 문자 합(MAX_BATCH_CHARS) 중 먼저 닿는 쪽에서 끊는다. 입력은 여기서 미리 자르고 빈 문자열을 메운다.
    static List<List<String>> batches(List<String> texts, int batchSize) {
        List<List<String>> result = new ArrayList<>();
        List<String> current = new ArrayList<>();
        int chars = 0;
        for (String text : texts) {
            String input = capInput(text);
            if (!current.isEmpty() && (current.size() >= batchSize || chars + input.length() > MAX_BATCH_CHARS)) {
                result.add(current);
                current = new ArrayList<>();
                chars = 0;
            }
            current.add(input);
            chars += input.length();
        }
        result.add(current);
        return result;
    }

    // 빈 문자열은 400 으로 거절돼 묶음 전체가 실패한다 — 공백 하나로 바꿔 자리(순서)를 지킨다
    static String capInput(String text) {
        if (text == null || text.isBlank()) {
            return " ";
        }
        return text.length() > MAX_INPUT_CHARS ? text.substring(0, MAX_INPUT_CHARS) : text;
    }

    private List<float[]> timedBatch(List<String> batch) {
        long queued = System.nanoTime();
        return limiter.run(() -> {
            long started = System.nanoTime();
            waitTimer.record(started - queued, TimeUnit.NANOSECONDS);
            try {
                // 타임아웃도 다시 부른다 — 드물게 응답이 멈추는 요청이 있고(실측), 거절·무응답이라 다시 보내도 중복 과금이 미미하다
                return retry.run("embedding", () -> embedBatch(batch), true);
            } finally {
                callTimer.record(System.nanoTime() - started, TimeUnit.NANOSECONDS);
            }
        });
    }

    private List<float[]> embedBatch(List<String> batch) {
        float[][] vectors = post(requestBody(batch), batch.size());
        int filled = 0;
        for (float[] vector : vectors) {
            if (vector != null) {
                filled++;
            }
        }
        // 200 인데 벡터가 모자라면 본문에 오류가 실린 것이다(업스트림 오류를 200 으로 돌려주는 경우) — 서버 오류로 보고 다시 부른다
        if (filled != batch.size()) {
            log.error("OpenRouter 임베딩 응답 개수 불일치 [요청 {}, 응답 {}, model={}]", batch.size(), filled, modelId);
            throw new OpenRouterApiException("EMBEDDING_COUNT_MISMATCH", 502, null);
        }
        return List.of(vectors);
    }

    private String requestBody(List<String> batch) {
        ObjectNode body = objectMapper.createObjectNode();
        body.put("model", modelId);
        ArrayNode input = body.putArray("input");
        batch.forEach(input::add);
        body.put("encoding_format", "float");
        if (dimensions > 0) {
            body.put("dimensions", dimensions);
        }
        return body.toString();
    }

    // 호출측은 벡터가 단위 길이(코사인 = 내적)라고 본다. text-embedding-3 은 이미 단위 길이지만 모델을 바꿔도 깨지지 않게 여기서 맞춘다.
    private static float[] normalized(float[] values, int length) {
        float[] vector = java.util.Arrays.copyOf(values, length);
        double sumOfSquares = 0;
        for (float value : vector) {
            sumOfSquares += (double) value * value;
        }
        double norm = Math.sqrt(sumOfSquares);
        if (norm > 0 && Math.abs(norm - 1.0) > 1e-3) {
            for (int i = 0; i < vector.length; i++) {
                vector[i] = (float) (vector[i] / norm);
            }
        }
        return vector;
    }

    // 응답을 문자열·JSON 트리로 올리지 않고 스트림에서 바로 float 배열로 읽는다 — 3,072차원 × 100문장 묶음 하나가 본문만 6MB 를 넘어
    // 트리로 올리면 묶음마다 수십 MB 가 잠깐 힙에 뜬다(동시 묶음 수만큼). 자리는 index 로 맞추고 못 채운 자리는 null 로 둔다.
    private float[][] post(String body, int expected) {
        try {
            return restClient.post()
                    .uri("/embeddings")
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + properties.apiKey())
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(body)
                    .exchange((request, response) -> {
                        if (response.getStatusCode().isError()) {
                            String errorBody = new String(response.getBody().readAllBytes(), StandardCharsets.UTF_8);
                            int status = response.getStatusCode().value();
                            Duration retryAfter = RetryAfterHeader.parse(
                                    response.getHeaders().getFirst(HttpHeaders.RETRY_AFTER), Instant.now());
                            log.error("OpenRouter 임베딩 호출 실패 [HTTP {}{} / model={}]: {}", status,
                                    retryAfter == null ? "" : ", Retry-After " + retryAfter.toMillis() + "ms", modelId,
                                    abbreviate(errorBody));
                            throw new OpenRouterApiException("HTTP_" + status, status, retryAfter, null);
                        }
                        try {
                            return readVectors(response.getBody(), expected);
                        } catch (JsonProcessingException e) {
                            throw new OpenRouterApiException("INVALID_JSON", 200, e);
                        }
                        // 그 밖의 IOException(읽는 중 끊김·타임아웃)은 RestClient 가 ResourceAccessException 으로 감싼다
                    });
        } catch (ResourceAccessException e) {
            log.error("OpenRouter 임베딩 연결 실패: {}", e.getMessage());
            throw new OpenRouterApiException(e);
        } catch (OpenRouterApiException e) {
            throw e;
        } catch (RestClientException e) {
            log.error("OpenRouter 임베딩 호출 실패: {}", e.getMessage(), e);
            throw new OpenRouterApiException(e);
        }
    }

    // {"data":[{"index":0,"embedding":[...]}, ...], ...} — data 밖의 필드(usage·error 등)는 건너뛴다
    static float[][] readVectors(InputStream in, int expected) throws IOException {
        float[][] vectors = new float[expected][];
        try (JsonParser parser = JSON_FACTORY.createParser(in)) {
            if (parser.nextToken() != JsonToken.START_OBJECT) {
                return vectors;
            }
            while (parser.nextToken() == JsonToken.FIELD_NAME) {
                String field = parser.currentName();
                JsonToken value = parser.nextToken();
                if (!"data".equals(field) || value != JsonToken.START_ARRAY) {
                    parser.skipChildren();
                    continue;
                }
                int position = 0;
                while (parser.nextToken() == JsonToken.START_OBJECT) {
                    readItem(parser, vectors, position++);
                }
            }
        }
        return vectors;
    }

    private static void readItem(JsonParser parser, float[][] vectors, int position) throws IOException {
        int index = position;
        float[] embedding = null;
        while (parser.nextToken() == JsonToken.FIELD_NAME) {
            String field = parser.currentName();
            JsonToken value = parser.nextToken();
            if ("index".equals(field) && value == JsonToken.VALUE_NUMBER_INT) {
                index = parser.getIntValue();
            } else if ("embedding".equals(field) && value == JsonToken.START_ARRAY) {
                float[] buffer = new float[1536];
                int length = 0;
                JsonToken token;
                while ((token = parser.nextToken()) != JsonToken.END_ARRAY) {
                    if (token == null) {
                        throw new com.fasterxml.jackson.core.io.JsonEOFException(parser, JsonToken.START_ARRAY,
                                "임베딩 배열이 끝나기 전에 응답이 끝남");
                    }
                    if (length == buffer.length) {
                        buffer = java.util.Arrays.copyOf(buffer, length * 2);
                    }
                    buffer[length++] = parser.getFloatValue();
                }
                embedding = length == 0 ? null : normalized(buffer, length);
            } else {
                parser.skipChildren();
            }
        }
        // 범위 밖·중복 index 는 버린다 — 채우지 못한 자리가 남아 호출측이 개수 불일치로 다시 부른다
        if (embedding != null && index >= 0 && index < vectors.length && vectors[index] == null) {
            vectors[index] = embedding;
        }
    }

    private static String abbreviate(String text) {
        return text.length() > 500 ? text.substring(0, 500) + "…" : text;
    }
}
