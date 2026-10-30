package kr.moondeuk.api.review.generation.application.staged;

import java.util.ArrayList;
import java.util.List;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import kr.moondeuk.api.review.generation.domain.staged.ChunkOutcome.FilterVerdict;
import kr.moondeuk.api.review.generation.exception.QuizJsonParseException;
import kr.moondeuk.api.review.quiz.domain.QuizCommand;

// 단계 파이프라인 구조화 응답 파서 — 개념별 생성 문항(QUIZZES_WITH_EVIDENCE_SCHEMA)·필터 판정(QUIZ_FILTER_SCHEMA). ConceptJson 과 같은 관대 규칙: 항목 하나의 구조 위반
// (quiz 가 정수 아님·keep 이 불리언 아님)은 그 항목만 버리고 reason 이 없으면 빈 문자열, score 가 정수가 아니면 null. JSON 자체가 깨졌거나 루트가 객체가
// 아니면 QuizJsonParseException — 호출 측이 청크 FAILED 로 격리한다.
public final class StagedJson {

    private final ObjectMapper objectMapper = new ObjectMapper();

    // 담당 개념 생성 응답의 문항 하나 — conceptIndex 가 없거나 정수가 아니면 null. negative 는 부정형 표기(없으면 false).
    // evidence 는 근거 원문(단계 파이프라인 스키마만 받는다, 없으면 빈 문자열)
    public record ConceptQuiz(Integer conceptIndex, QuizCommand quiz, boolean negative, String evidence) {

        public ConceptQuiz(Integer conceptIndex, QuizCommand quiz, boolean negative) {
            this(conceptIndex, quiz, negative, "");
        }

        public ConceptQuiz(Integer conceptIndex, QuizCommand quiz) {
            this(conceptIndex, quiz, false);
        }
    }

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

    public List<ConceptQuiz> parseQuizzes(String json) {
        JsonNode root = read(json);
        List<ConceptQuiz> quizzes = new ArrayList<>();
        for (JsonNode node : array(root, "quizzes")) {
            if (!node.isObject()) {
                continue;
            }
            JsonNode choicesNode = node.get("choices");
            List<String> choices = new ArrayList<>();
            if (choicesNode != null && choicesNode.isArray()) {
                for (JsonNode choice : choicesNode) {
                    choices.add(choice.isTextual() ? choice.asText() : "");
                }
            }
            JsonNode indexNode = node.get("conceptIndex");
            Integer conceptIndex = indexNode != null && indexNode.isIntegralNumber() ? indexNode.intValue() : null;
            JsonNode negativeNode = node.get("negative");
            boolean negative = negativeNode != null && negativeNode.isBoolean() && negativeNode.booleanValue();
            quizzes.add(new ConceptQuiz(conceptIndex,
                    new QuizCommand(text(node, "question"), text(node, "answer"), choices), negative,
                    text(node, "evidence")));
        }
        return quizzes;
    }

    // "개념명: 한 줄 정의" → [개념명, 정의]. 구분자가 없으면 전체가 개념명, 정의는 빈 문자열
    public static String[] splitNameDefinition(String line) {
        String stripped = line == null ? "" : line.strip();
        int colon = stripped.indexOf(':');
        if (colon < 0) {
            colon = stripped.indexOf('：');
        }
        if (colon < 0) {
            return new String[] {stripped, ""};
        }
        if (colon == 0) {
            // 이름 없이 정의만 온 줄 — 이름이 비어 상위가 버린다
            return new String[] {"", stripped.substring(1).strip()};
        }
        return new String[] {stripped.substring(0, colon).strip(), stripped.substring(colon + 1).strip()};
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
