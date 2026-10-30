package kr.moondeuk.api.review.generation.application.staged;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import org.springframework.stereotype.Component;

import kr.moondeuk.api.review.generation.application.dto.LlmCallRecord;
import kr.moondeuk.api.review.generation.domain.TokenEstimator;
import kr.moondeuk.api.review.generation.exception.QuizJsonParseException;
import kr.moondeuk.api.review.generation.infrastructure.ai.LlmClient;
import kr.moondeuk.api.review.generation.infrastructure.ai.LlmConcurrencyLimiter;
import kr.moondeuk.api.review.generation.infrastructure.ai.LlmSchemas;
import kr.moondeuk.api.review.generation.domain.staged.ChunkOutcome.Concept;
import lombok.extern.slf4j.Slf4j;

// 청크별 개념 추출 — 청크 원문을 요청 프롬프트(conceptUser, {document})로 STAGED_CONCEPT_SCHEMA 구조화 호출해 "개념명: 정의"
// 줄을 나누고 1-base 번호를 붙인다. 청크 제목(title)도 함께 받는다 — 저장 시 topic.title(varchar 100)이라 100자에서 자른다. 이름 빈 항목은 버린다. 개수 상한은 기본 없음 — maxConcepts 를 주면(워크벤치 실험) 응답을 받은 뒤 그만큼 절삭한다(모델에는 개수를 말하지 않는다). 시스템 프롬프트도 요청(conceptSystem)을 그대로 쓴다.
// 응답 JSON 이 깨지면 예외 전파 — 호출 측이 그 청크만 FAILED 로 격리한다. 전역 병합 없음(청크 안에서만 개념이 산다).
@Slf4j
@Component
public class ConceptStage {

    static final String KIND = "concept";
    static final String SCHEMA_NAME = "concepts";
    // 개념 수 상한이 없고 OpenAI reasoning 토큰도 출력 상한에 들어간다 — 2048 은 빽빽한 청크에서 JSON 이 잘렸다(2026-10-21 로컬 실측)
    static final int MAX_OUTPUT_TOKENS = 8192;
    static final int MAX_TITLE_CHARS = 100;

    private final LlmClient llmClient;
    private final LlmConcurrencyLimiter limiter;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public ConceptStage(LlmClient llmClient, LlmConcurrencyLimiter limiter) {
        this.llmClient = llmClient;
        this.limiter = limiter;
    }

    // title 은 응답에 없으면 빈 문자열 — 폴백은 저장 단계(StagedGeneration)가 정한다
    public record Result(String title, String learningGoal, List<Concept> concepts, LlmCallRecord call) {
        public Result {
            concepts = List.copyOf(concepts);
        }
    }

    public Result run(String document, StagedPrompts prompts, String modelId, Integer maxConcepts, int chunkIndex) {
        String userPrompt = PromptText.render(prompts.conceptUser(),
                Map.of("document", document));
        long start = System.nanoTime();
        String response = limiter.run(() -> llmClient.completeStructured(modelId, prompts.conceptSystem(),
                userPrompt, SCHEMA_NAME, LlmSchemas.STAGED_CONCEPT_SCHEMA, MAX_OUTPUT_TOKENS));
        long durationMs = (System.nanoTime() - start) / 1_000_000;

        JsonNode root = read(response);
        List<Concept> concepts = new ArrayList<>();
        JsonNode array = root.get("concepts");
        if (array != null && array.isArray()) {
            for (JsonNode node : array) {
                if (maxConcepts != null && concepts.size() >= maxConcepts) {
                    break;
                }
                if (!node.isTextual()) {
                    continue;
                }
                String[] parts = StagedJson.splitNameDefinition(node.asText());
                if (parts[0].isBlank()) {
                    continue;
                }
                concepts.add(new Concept(concepts.size() + 1, parts[0], parts[1]));
            }
        }
        String title = text(root, "title");
        if (title.length() > MAX_TITLE_CHARS) {
            title = title.substring(0, MAX_TITLE_CHARS);
        }
        String learningGoal = text(root, "learningGoal");
        LlmCallRecord call = new LlmCallRecord(KIND, chunkIndex, modelId, TokenEstimator.estimateTokens(userPrompt),
                TokenEstimator.estimateTokens(response), durationMs);
        log.info("단계 파이프라인 개념 추출 [chunk={}, concepts={}, model={}]", chunkIndex, concepts.size(), modelId);
        return new Result(title, learningGoal, concepts, call);
    }

    private static String text(JsonNode root, String field) {
        JsonNode node = root.get(field);
        return node != null && node.isTextual() ? node.asText().strip() : "";
    }

    // StagedJson.read 와 같은 규칙 — 루트가 객체가 아니면 structure, JSON 이 깨지면 syntax
    private JsonNode read(String json) {
        try {
            JsonNode root = objectMapper.readTree(json);
            if (root == null || !root.isObject()) {
                throw new QuizJsonParseException("structure", null);
            }
            return root;
        } catch (QuizJsonParseException e) {
            throw e;
        } catch (Exception e) {
            throw new QuizJsonParseException("syntax", e);
        }
    }
}
