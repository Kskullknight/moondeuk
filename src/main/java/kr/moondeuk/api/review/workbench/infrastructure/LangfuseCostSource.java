package kr.moondeuk.api.review.workbench.infrastructure;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import kr.moondeuk.api.review.generation.infrastructure.ai.LangfuseTracingConfig;
import kr.moondeuk.api.review.workbench.application.WorkbenchCostSource;
import kr.moondeuk.api.review.workbench.application.WorkbenchTraceContext;
import kr.moondeuk.api.review.workbench.domain.TracedLlmCall;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.util.UriBuilder;

import java.util.ArrayList;
import java.util.List;

// Langfuse Public API로 실행별 LLM 관측(GENERATION)을 조회한다 — 스팬 메타데이터 workbench_run_id로 필터.
// 비용(totalCost)은 Langfuse model definition으로 계산된 값 — 매칭 안 되는 모델은 null로 온다.
// OTel 내보내기 지연(수 초)이 있어 완료 직후엔 비어 있을 수 있다 — 호출 측(UI)이 다시 불러온다.
@Slf4j
@Component
@ConditionalOnProperty(name = "app.observability.provider", havingValue = "langfuse")
public class LangfuseCostSource implements WorkbenchCostSource {

    private static final int PAGE = 100;

    private final RestClient client;
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final boolean enabled;

    public LangfuseCostSource(@Value("${app.observability.langfuse.enabled}") boolean enabled,
                              @Value("${app.observability.langfuse.public-key}") String publicKey,
                              @Value("${app.observability.langfuse.secret-key}") String secretKey,
                              @Value("${app.workbench.langfuse.api-url:https://cloud.langfuse.com/api/public}")
                              String apiUrl) {
        boolean hasKeys = publicKey != null && !publicKey.isBlank()
                && secretKey != null && !secretKey.isBlank();
        this.enabled = enabled && hasKeys;
        this.client = RestClient.builder().baseUrl(apiUrl)
                .defaultHeader("Authorization", LangfuseTracingConfig.basicAuthHeader(
                        publicKey == null ? "" : publicKey, secretKey == null ? "" : secretKey))
                .build();
    }

    @Override
    public List<TracedLlmCall> fetch(String runId) {
        if (!enabled) {
            throw new IllegalStateException("Langfuse 트레이싱이 꺼져 있어 비용을 불러올 수 없습니다 "
                    + "(app.observability.langfuse.enabled / public-key / secret-key)");
        }
        List<TracedLlmCall> calls = new ArrayList<>();
        String cursor = null;
        do {
            String current = cursor;
            String json = client.get().uri(uri -> observationsUri(uri, runId, current))
                    .retrieve().body(String.class);
            JsonNode root = parse(json);
            calls.addAll(parseCalls(root, runId));
            JsonNode next = root.path("meta").path("cursor");
            cursor = next.isTextual() && !next.asText().isBlank() ? next.asText() : null;
        } while (cursor != null);
        log.info("Langfuse 비용 조회 [runId={}, calls={}]", runId, calls.size());
        return calls;
    }

    private static java.net.URI observationsUri(UriBuilder uri, String runId, String cursor) {
        String filter = "[{\"column\":\"metadata\",\"operator\":\"contains\",\"key\":\""
                + WorkbenchTraceContext.RUN_ID + "\",\"value\":\"" + runId + "\",\"type\":\"stringObject\"}]";
        UriBuilder builder = uri.path("/v2/observations")
                .queryParam("type", "GENERATION")
                .queryParam("limit", PAGE)
                .queryParam("filter", filter);
        if (cursor != null) {
            builder = builder.queryParam("cursor", cursor);
        }
        return builder.build();
    }

    // v2/observations 응답 → 호출 목록. 패키지 공개 — 파싱 테스트용.
    // 서버 filter 파라미터의 조건 스키마는 문서로만 확인된 상태라, runId 일치 여부를 파서가 최종 가드한다.
    static List<TracedLlmCall> parseCalls(JsonNode root, String runId) {
        List<TracedLlmCall> calls = new ArrayList<>();
        for (JsonNode observation : root.path("data")) {
            JsonNode meta = observation.path("metadata");
            if (!runId.equals(textOrNull(meta.path(WorkbenchTraceContext.RUN_ID)))) {
                continue;
            }
            JsonNode cost = observation.path("totalCost");
            calls.add(new TracedLlmCall(
                    textOrNull(meta.path(WorkbenchTraceContext.PIPELINE)),
                    textOrNull(observation.path("providedModelName")),
                    observation.path("usageDetails").path("input").asLong(0),
                    observation.path("usageDetails").path("output").asLong(0),
                    cost.isNumber() ? cost.asDouble() : null));
        }
        return calls;
    }

    private static String textOrNull(JsonNode node) {
        return node.isTextual() ? node.asText() : null;
    }

    private JsonNode parse(String json) {
        try {
            return objectMapper.readTree(json == null ? "{}" : json);
        } catch (Exception e) {
            throw new IllegalStateException("Langfuse 응답 파싱 실패", e);
        }
    }
}
