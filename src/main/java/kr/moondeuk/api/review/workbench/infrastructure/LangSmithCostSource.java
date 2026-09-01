package kr.moondeuk.api.review.workbench.infrastructure;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import kr.moondeuk.api.review.workbench.application.WorkbenchCostSource;
import kr.moondeuk.api.review.workbench.application.WorkbenchTraceContext;
import kr.moondeuk.api.review.workbench.domain.TracedLlmCall;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

// LangSmith REST API로 실행별 LLM run을 조회한다 — 스팬 메타데이터 workbench_run_id로 필터.
// 비용(total_cost)은 LangSmith 가격표(Model Pricing Map)로 계산된 값 — 매칭 안 되는 모델은 null로 온다.
// OTel 내보내기 지연(수 초)이 있어 완료 직후엔 비어 있을 수 있다 — 호출 측(UI)이 다시 불러온다.
@Slf4j
@Component
@ConditionalOnProperty(name = "app.observability.provider", havingValue = "langsmith")
public class LangSmithCostSource implements WorkbenchCostSource {

    private static final int PAGE = 100;

    private final RestClient client;
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final boolean enabled;
    private final String project;
    private volatile String sessionId;

    public LangSmithCostSource(@Value("${app.observability.langsmith.enabled}") boolean enabled,
                               @Value("${app.observability.langsmith.api-key}") String apiKey,
                               @Value("${app.observability.langsmith.project}") String project,
                               @Value("${app.workbench.langsmith.api-url:https://api.smith.langchain.com/api/v1}")
                               String apiUrl) {
        this.enabled = enabled && apiKey != null && !apiKey.isBlank();
        this.project = project;
        this.client = RestClient.builder().baseUrl(apiUrl).defaultHeader("x-api-key", apiKey == null ? "" : apiKey)
                .build();
    }

    @Override
    public List<TracedLlmCall> fetch(String runId) {
        if (!enabled) {
            throw new IllegalStateException("LangSmith 트레이싱이 꺼져 있어 비용을 불러올 수 없습니다 "
                    + "(app.observability.langsmith.enabled / api-key)");
        }
        String session = resolveSession();
        List<TracedLlmCall> calls = new ArrayList<>();
        String cursor = null;
        do {
            Map<String, Object> body = new java.util.LinkedHashMap<>();
            body.put("session", List.of(session));
            body.put("run_type", "llm");
            body.put("limit", PAGE);
            body.put("filter", "has(metadata, '{\"" + WorkbenchTraceContext.RUN_ID + "\":\"" + runId + "\"}')");
            body.put("select", List.of("id", "prompt_tokens", "completion_tokens", "total_cost", "extra"));
            if (cursor != null) {
                body.put("cursor", cursor);
            }
            String json = client.post().uri("/runs/query").body(body).retrieve().body(String.class);
            JsonNode root = parse(json);
            calls.addAll(parseCalls(root));
            JsonNode next = root.path("cursors").path("next");
            cursor = next.isTextual() && !next.asText().isBlank() ? next.asText() : null;
        } while (cursor != null);
        log.info("LangSmith 비용 조회 [runId={}, calls={}]", runId, calls.size());
        return calls;
    }

    // 프로젝트 이름 → 세션 id (1회 조회 후 캐시)
    private String resolveSession() {
        if (sessionId != null) {
            return sessionId;
        }
        String json = client.get().uri(uri -> uri.path("/sessions").queryParam("name", project).build())
                .retrieve().body(String.class);
        JsonNode sessions = parse(json);
        if (!sessions.isArray() || sessions.isEmpty()) {
            throw new IllegalStateException("LangSmith 프로젝트를 찾을 수 없습니다: " + project);
        }
        sessionId = sessions.get(0).path("id").asText();
        return sessionId;
    }

    // runs/query 응답 → 호출 목록. 패키지 공개 — 파싱 테스트용
    static List<TracedLlmCall> parseCalls(JsonNode root) {
        List<TracedLlmCall> calls = new ArrayList<>();
        for (JsonNode run : root.path("runs")) {
            JsonNode meta = run.path("extra").path("metadata");
            JsonNode cost = run.path("total_cost");
            calls.add(new TracedLlmCall(
                    textOrNull(meta.path(WorkbenchTraceContext.PIPELINE)),
                    textOrNull(meta.path("ls_model_name")),
                    run.path("prompt_tokens").asLong(0),
                    run.path("completion_tokens").asLong(0),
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
            throw new IllegalStateException("LangSmith 응답 파싱 실패", e);
        }
    }
}
