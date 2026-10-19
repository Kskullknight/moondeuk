package kr.moondeuk.api.review.generation.infrastructure.ai.openai;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import kr.moondeuk.api.review.generation.exception.OpenAiApiException;
import kr.moondeuk.api.review.generation.infrastructure.ai.DecisionClient;
import kr.moondeuk.api.review.generation.infrastructure.ai.GenerationRetry;
import kr.moondeuk.api.review.generation.infrastructure.ai.RetryAfterHeader;
import lombok.extern.slf4j.Slf4j;

// OpenAI Decisions API(POST /v1/decisions, 2026-10 공개 베타, gpt-6-luna 전용) — choice 질문 1개를 보내고 선택·확률·확신도를 받는다.
// 출력 토큰이 없어 응답이 빠르고 과금은 입력 토큰뿐이다. 응답 모양은 2026-10-16 로컬 키 실측으로 확인:
//   {"answers":[{"type":"choice","name":..,"choice":"270","probabilities":[{"value":"0","probability":0.0},..],"confidence":0.39}],
//    "usage":{"input_tokens":382,..}}  — 거절은 answers[].type == "refusal".
// 키·RestClient 는 Responses API 클라이언트(OpenAiLlmClient)와 공유하고, 오류 매핑(429 Retry-After·5xx·연결 오류 → OpenAiApiException)도
// 같은 규칙이라 GenerationRetry 가 그대로 재시도한다. 워크벤치 실험 전용이라 트레이스 스팬은 남기지 않는다.
@Slf4j
@Component
public class OpenAiDecisionClient implements DecisionClient {

    private final RestClient restClient;
    private final OpenAiProperties properties;
    private final GenerationRetry retry;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public OpenAiDecisionClient(@Qualifier("openAiRestClient") RestClient restClient, OpenAiProperties properties,
                                GenerationRetry retry) {
        this.restClient = restClient;
        this.properties = properties;
        this.retry = retry;
    }

    @Override
    public ChoiceDecision choose(String modelId, List<InputPart> input, String imageDetail, ChoiceQuestion question) {
        if (!properties.isConfigured()) {
            throw new IllegalStateException(
                    "app.ai.openai.api-key(OPENAI_API_KEY)가 설정되지 않아 Decisions API 를 쓸 수 없습니다");
        }
        String model = OpenAiLlmClient.bareModelId(modelId);
        String body = requestBody(model, input, imageDetail, question);
        return retry.run("decide", () -> {
            long start = System.nanoTime();
            JsonNode response = post(body);
            long durationMs = (System.nanoTime() - start) / 1_000_000;
            return parse(response, question.name(), durationMs);
        });
    }

    private String requestBody(String model, List<InputPart> input, String imageDetail, ChoiceQuestion question) {
        try {
            ObjectNode root = objectMapper.createObjectNode();
            root.put("model", model);
            ObjectNode user = root.putArray("input").addObject().put("role", "user");
            ArrayNode content = user.putArray("content");
            for (InputPart part : input) {
                if (part instanceof TextPart text) {
                    content.addObject().put("type", "input_text").put("text", text.text());
                } else if (part instanceof ImagePart image) {
                    ObjectNode node = content.addObject().put("type", "input_image")
                            .put("image_url", "data:" + image.mimeType() + ";base64,"
                                    + Base64.getEncoder().encodeToString(image.bytes()));
                    if (imageDetail != null && !imageDetail.isBlank()) {
                        node.put("detail", imageDetail);
                    }
                }
            }
            ObjectNode q = root.putArray("questions").addObject();
            q.put("name", question.name());
            q.put("type", "choice");
            q.put("instructions", question.instructions());
            ArrayNode choices = q.putArray("choices");
            question.choices().forEach(c -> choices.addObject().put("value", c.value()).put("description", c.description()));
            return objectMapper.writeValueAsString(root);
        } catch (IOException e) {
            throw new IllegalStateException("Decisions 요청 본문 직렬화 실패", e);
        }
    }

    private static ChoiceDecision parse(JsonNode response, String questionName, long durationMs) {
        long inputTokens = response.path("usage").path("input_tokens").asLong(0);
        JsonNode answer = null;
        for (JsonNode item : response.path("answers")) {
            if (questionName.equals(item.path("name").asText())) {
                answer = item;
                break;
            }
        }
        if (answer == null) {
            throw new OpenAiApiException("DECISION_ANSWER_MISSING", 200, null);
        }
        if (!"choice".equals(answer.path("type").asText())) {
            String reason = answer.path("refusal").asText(answer.path("reason").asText(answer.path("type").asText()));
            return new ChoiceDecision(null, List.of(), null, reason, inputTokens, durationMs);
        }
        List<Probability> probabilities = new ArrayList<>();
        for (JsonNode p : answer.path("probabilities")) {
            probabilities.add(new Probability(p.path("value").asText(), p.path("probability").asDouble()));
        }
        JsonNode confidence = answer.path("confidence");
        return new ChoiceDecision(answer.path("choice").asText(null), probabilities,
                confidence.isNumber() ? confidence.asDouble() : null, null, inputTokens, durationMs);
    }

    // OpenAiLlmClient.post 와 같은 오류 매핑 — 상세 본문은 로그로만, 예외에는 코드·상태(429 는 Retry-After)만
    private JsonNode post(String body) {
        String raw;
        try {
            raw = restClient.post()
                    .uri("/decisions")
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + properties.apiKey())
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(body)
                    .retrieve()
                    .onStatus(HttpStatusCode::isError, (request, response) -> {
                        String errorBody = new String(response.getBody().readAllBytes(), StandardCharsets.UTF_8);
                        int status = response.getStatusCode().value();
                        Duration retryAfter = RetryAfterHeader.parse(
                                response.getHeaders().getFirst(HttpHeaders.RETRY_AFTER), Instant.now());
                        log.error("OpenAI Decisions 호출 실패 [HTTP {}]: {}", status, errorBody);
                        throw new OpenAiApiException(errorCode(errorBody, status), status, retryAfter, null);
                    })
                    .body(String.class);
        } catch (ResourceAccessException e) {
            log.error("OpenAI Decisions 연결 실패: {}", e.getMessage(), e);
            throw new OpenAiApiException(e);
        } catch (OpenAiApiException e) {
            throw e;
        } catch (RestClientException e) {
            log.error("OpenAI Decisions 호출 실패: {}", e.getMessage(), e);
            throw new OpenAiApiException(e);
        }
        try {
            return objectMapper.readTree(raw == null ? "{}" : raw);
        } catch (IOException e) {
            throw new OpenAiApiException("INVALID_JSON", 200, e);
        }
    }

    private String errorCode(String errorBody, int status) {
        try {
            JsonNode error = objectMapper.readTree(errorBody).path("error");
            String code = error.path("code").asText(null);
            if (code != null && !code.isBlank()) {
                return code;
            }
            String type = error.path("type").asText(null);
            return type != null && !type.isBlank() ? type : "HTTP_" + status;
        } catch (IOException e) {
            return "HTTP_" + status;
        }
    }
}
