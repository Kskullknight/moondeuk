package kr.moondeuk.api.review.workbench.application.concept;

import java.util.ArrayList;
import java.util.List;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import kr.moondeuk.api.review.generation.application.staged.StagedJson;
import kr.moondeuk.api.review.generation.application.staged.StagedJson.ConceptQuiz;
import kr.moondeuk.api.review.generation.exception.QuizJsonParseException;
import kr.moondeuk.api.review.quiz.domain.QuizCommand;
import kr.moondeuk.api.review.workbench.domain.QuizRule;
import kr.moondeuk.api.review.workbench.domain.Violation;
import kr.moondeuk.api.review.workbench.domain.Violation.Source;

// 개념 실험의 구조화 응답(completeStructured 가 돌려준 JSON 본문) 파서 — 운영 LlmResponseParser 와 분리해 실험 스키마를
// 자유롭게 바꾼다. 관대하게 읽는다: 항목 하나의 구조 위반은 그 항목만 버리고, 번호가 없거나 정수가 아니면 null 로 둬
// 상위(ConceptPlan.linkError)가 MISSING 으로 분류한다. JSON 자체가 깨졌으면 QuizJsonParseException.
public final class ConceptJson {

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final StagedJson stagedJson = new StagedJson();

    // 구간별 지식 노드 추출 응답의 노드 하나 — title 이 개념명, 나머지는 definition 으로 합친다(ConceptNode.definition)
    public record ConceptNode(String title, String summary, List<String> keyMechanisms, List<String> tradeOffs) {

        public ConceptNode {
            keyMechanisms = List.copyOf(keyMechanisms);
            tradeOffs = List.copyOf(tradeOffs);
        }

        // 병합·생성·판정 프롬프트와 UI 가 쓰는 한 줄 정의 — 요약 뒤에 메커니즘·트레이드오프를 이어 붙여 담당 개념 지시가
        // 어떤 측면을 물어야 하는지까지 전달한다. 비어 있는 부분은 생략
        public String definition() {
            List<String> parts = new ArrayList<>();
            if (!summary.isBlank()) {
                parts.add(summary.strip());
            }
            if (!keyMechanisms.isEmpty()) {
                parts.add("메커니즘: " + String.join("; ", keyMechanisms));
            }
            if (!tradeOffs.isEmpty()) {
                parts.add("조건·트레이드오프: " + String.join("; ", tradeOffs));
            }
            return String.join(" | ", parts);
        }
    }

    // 전역 병합 응답 묶음 하나 — members 는 입력 후보 번호(1-base)
    public record MergeGroup(String name, String definition, List<Integer> members) {
    }

    // LLM 개념 분할 응답의 개념 하나 — fragments 는 조각 번호(1-base, 프롬프트의 [n])
    public record SegmentedConcept(String name, String definition, List<Integer> fragments) {
    }

    public record Segmentation(String learningGoal, List<SegmentedConcept> concepts) {
    }

    // 규칙 판정 응답의 문항 하나 — quiz 는 프롬프트의 [문항 n] 번호(1-base), violations 는 JUDGE 출처 위반
    public record Verdict(int quiz, List<Violation> violations) {
        public Verdict {
            violations = List.copyOf(violations);
        }
    }

    // 판정 응답 — 번호가 정수가 아닌 항목은 버리고, 모르는 규칙 이름이나 OVERFLOW(코드 전용)는 그 위반만 버린다
    public List<Verdict> parseVerdicts(String json) {
        JsonNode root = read(json);
        List<Verdict> verdicts = new ArrayList<>();
        for (JsonNode node : array(root, "verdicts")) {
            if (!node.isObject()) {
                continue;
            }
            JsonNode quiz = node.get("quiz");
            if (quiz == null || !quiz.isIntegralNumber()) {
                continue;
            }
            List<Violation> violations = new ArrayList<>();
            for (JsonNode violation : array(node, "violations")) {
                if (!violation.isObject()) {
                    continue;
                }
                QuizRule rule = ruleOf(text(violation, "rule"));
                if (rule == null || rule == QuizRule.OVERFLOW) {
                    continue;
                }
                violations.add(new Violation(rule, Source.JUDGE, text(violation, "reason")));
            }
            verdicts.add(new Verdict(quiz.intValue(), violations));
        }
        return verdicts;
    }

    private static QuizRule ruleOf(String name) {
        try {
            return QuizRule.valueOf(name.strip().toUpperCase(java.util.Locale.ROOT));
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    // 지식 노드 추출 응답 — 제목이 빈 노드는 버리고, 문자열이 아닌 배열 항목은 그 항목만 버린다
    public List<ConceptNode> parseNodes(String json) {
        JsonNode root = read(json);
        List<ConceptNode> nodes = new ArrayList<>();
        for (JsonNode node : array(root, "nodes")) {
            if (!node.isObject() || text(node, "title").isBlank()) {
                continue;
            }
            nodes.add(new ConceptNode(text(node, "title"), text(node, "summary"), strings(node.get("key_mechanisms")),
                    strings(node.get("trade_offs"))));
        }
        return nodes;
    }

    public List<MergeGroup> parseMerge(String json) {
        JsonNode root = read(json);
        List<MergeGroup> groups = new ArrayList<>();
        for (JsonNode node : array(root, "groups")) {
            if (!node.isObject()) {
                continue;
            }
            groups.add(new MergeGroup(text(node, "name"), text(node, "definition"), integers(node.get("members"))));
        }
        return groups;
    }

    public Segmentation parseSegmentation(String json) {
        JsonNode root = read(json);
        List<SegmentedConcept> concepts = new ArrayList<>();
        for (JsonNode node : array(root, "concepts")) {
            if (!node.isObject() || text(node, "name").isBlank()) {
                continue;
            }
            concepts.add(new SegmentedConcept(text(node, "name"), text(node, "definition"),
                    integers(node.get("fragments"))));
        }
        return new Segmentation(text(root, "learningGoal"), concepts);
    }

    // 단계 파이프라인과 같은 생성 응답 스키마 — 파서는 StagedJson 한 곳에 둔다
    public List<ConceptQuiz> parseQuizzes(String json) {
        return stagedJson.parseQuizzes(json);
    }

    // "개념명: 한 줄 정의" → [개념명, 정의] (StagedJson.splitNameDefinition)
    public static String[] splitNameDefinition(String line) {
        return StagedJson.splitNameDefinition(line);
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

    private static List<String> strings(JsonNode node) {
        List<String> values = new ArrayList<>();
        if (node != null && node.isArray()) {
            for (JsonNode value : node) {
                if (value.isTextual() && !value.asText().isBlank()) {
                    values.add(value.asText().strip());
                }
            }
        }
        return values;
    }

    private static List<Integer> integers(JsonNode node) {
        List<Integer> values = new ArrayList<>();
        if (node != null && node.isArray()) {
            for (JsonNode value : node) {
                if (value.isIntegralNumber()) {
                    values.add(value.intValue());
                }
            }
        }
        return values;
    }
}
