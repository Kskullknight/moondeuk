package kr.moondeuk.api.review.workbench.application.staged;

import java.util.ArrayList;
import java.util.List;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import kr.moondeuk.api.review.generation.exception.QuizJsonParseException;
import kr.moondeuk.api.review.workbench.domain.staged.ChunkOutcome.FilterVerdict;

// 단계 파이프라인 구조화 응답 파서 — 필터 판정(QUIZ_FILTER_SCHEMA). ConceptJson 과 같은 관대 규칙: 항목 하나의 구조 위반
// (quiz 가 정수 아님·keep 이 불리언 아님)은 그 항목만 버리고 reason 이 없으면 빈 문자열, score 가 정수가 아니면 null. JSON 자체가 깨졌거나 루트가 객체가
// 아니면 QuizJsonParseException — 호출 측이 청크 FAILED 로 격리한다.
public final class StagedJson {

    private final ObjectMapper objectMapper = new ObjectMapper();

    public List<FilterVerdict> parseFilterVerdicts(String json) {
        JsonNode root = read(json);
        List<FilterVerdict> verdicts = new ArrayList<>();
        for (JsonNode node : array(root, "verdicts")) {
            if (!node.isObject()) {
                continue;
            }
            JsonNode quiz = node.get("quiz");
            JsonNode keep = node.get("keep");
            if (quiz == null || !quiz.isIntegralNumber() || keep == null || !keep.isBoolean()) {
                continue;
            }
            JsonNode score = node.get("score");
            verdicts.add(new FilterVerdict(quiz.intValue(), keep.booleanValue(), text(node, "reason"),
                    score != null && score.isIntegralNumber() ? score.intValue() : null));
        }
        return verdicts;
    }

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

    private static Iterable<JsonNode> array(JsonNode root, String field) {
        JsonNode node = root.get(field);
        return node != null && node.isArray() ? node : List.of();
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value == null || !value.isTextual() ? "" : value.asText().strip();
    }
}
