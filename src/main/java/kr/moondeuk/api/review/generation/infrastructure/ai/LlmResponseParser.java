package kr.moondeuk.api.review.generation.infrastructure.ai;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import kr.moondeuk.api.review.generation.application.dto.ConceptExtraction;
import kr.moondeuk.api.review.generation.application.dto.SegmentImportance;
import kr.moondeuk.api.review.generation.domain.McqPremisePolicy;
import kr.moondeuk.api.review.generation.domain.RefusalQuizPolicy;
import kr.moondeuk.api.review.generation.exception.NotQuizzableSourceException;
import kr.moondeuk.api.review.generation.exception.QuizJsonParseException;
import kr.moondeuk.api.review.quiz.domain.QuizCommand;
import kr.moondeuk.api.review.quiz.exception.NoValidQuizException;
import lombok.extern.slf4j.Slf4j;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

// 벤더 공용 구조화 응답 파서 — LLM 이 돌려준 JSON 문자열을 DTO 로 바꾸고 퀴즈는 정제(sanitize)한다.
// 응답에서 텍스트 블록을 꺼내는 일은 벤더 응답 모양에 묶여 있어 각 클라이언트(Bedrock·OpenAI)가 맡고, 여기는 JSON 부터 본다.
// 빈이 아니다 — 클라이언트가 capture-content 설정으로 직접 만든다(테스트 생성자 호환).
@Slf4j
public class LlmResponseParser {

    static final int MAX_QUIZ_COUNT = 30;
    static final int CHOICE_COUNT = 4;

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final boolean captureContent;

    public LlmResponseParser(boolean captureContent) {
        this.captureContent = captureContent;
    }

    // 정제 결과 — droppedCount 는 구조 불량·거절 안내로 버린 수, premiseFlaggedCount 는 전제 표현 감지 수(드롭 안 함, 계측용)
    public record ParsedQuizzes(List<QuizCommand> quizzes, int droppedCount, int premiseFlaggedCount) {
    }

    // finishReason 은 파싱 실패 메시지에 담는 중단 사유(Bedrock stopReason / OpenAI incomplete 사유)
    public ParsedQuizzes parseQuizzes(String json, String finishReason) {
        List<QuizCommand> quizzes;
        try {
            Map<String, Object> parsed = objectMapper.readValue(json, new TypeReference<>() {});
            quizzes = objectMapper.convertValue(parsed.get("quizzes"), new TypeReference<List<QuizCommand>>() {});
        } catch (Exception e) {
            // raw 응답은 로그에 남기지 않는다 — 길이만 기록 (NFR-06)
            log.error("LLM 응답 파싱 실패 [중단 사유: {}, 응답 길이: {}]", finishReason, json.length(), e);
            throw new QuizJsonParseException(finishReason, e);
        }
        List<QuizCommand> valid = sanitize(quizzes);
        return new ParsedQuizzes(valid, quizzes.size() - valid.size(), logPremisePhrasing(valid));
    }

    // 중요도 JSON을 세그먼트 번호(1-base) 순 목록으로 변환 — 응답에 없는 번호는 weight 0, 범위 밖 번호는 무시
    public List<SegmentImportance> parseImportance(String json, int segmentCount, String finishReason) {
        List<SegmentImportance> result = new ArrayList<>();
        for (int i = 0; i < segmentCount; i++) {
            result.add(new SegmentImportance(i + 1, 0, ""));
        }
        try {
            Map<String, Object> parsed = objectMapper.readValue(json, new TypeReference<>() {});
            List<Map<String, Object>> segments = objectMapper.convertValue(
                    parsed.get("segments"), new TypeReference<>() {});
            for (Map<String, Object> entry : segments) {
                int index = ((Number) entry.get("segment")).intValue() - 1;
                if (index >= 0 && index < segmentCount) {
                    Object reason = entry.get("reason");
                    result.set(index, new SegmentImportance(index + 1, ((Number) entry.get("weight")).intValue(),
                            reason == null ? "" : reason.toString()));
                }
            }
        } catch (Exception e) {
            log.error("중요도 응답 파싱 실패 [응답 길이: {}]", json.length(), e);
            throw new QuizJsonParseException(finishReason, e);
        }
        return result;
    }

    // 개념 JSON → DTO. 빈 문자열 개념은 버린다
    public ConceptExtraction parseConcepts(String json, String finishReason) {
        try {
            Map<String, Object> parsed = objectMapper.readValue(json, new TypeReference<>() {});
            List<String> concepts = objectMapper.convertValue(parsed.get("concepts"),
                    new TypeReference<List<String>>() {});
            Object goal = parsed.get("learningGoal");
            return new ConceptExtraction(goal == null ? "" : goal.toString(),
                    concepts == null ? List.of() : concepts.stream()
                            .filter(concept -> concept != null && !concept.isBlank())
                            .map(String::strip)
                            .toList());
        } catch (Exception e) {
            log.error("개념 추출 응답 파싱 실패 [응답 길이: {}]", json.length(), e);
            throw new QuizJsonParseException(finishReason, e);
        }
    }

    // 폴더 제목(DEV-567) JSON → 문자열. 비어 있으면 빈 문자열 — 폴백(기존 이름 유지)은 호출자 몫.
    public String parseFolderTitle(String json, String finishReason) {
        try {
            Map<String, Object> parsed = objectMapper.readValue(json, new TypeReference<>() {});
            Object title = parsed.get("title");
            return title == null ? "" : title.toString();
        } catch (Exception e) {
            log.error("폴더 제목 응답 파싱 실패 [응답 길이: {}]", json.length(), e);
            throw new QuizJsonParseException(finishReason, e);
        }
    }

    // 객관식 전제 표현("다음 중 옳은 것은?" 류) 문항을 감지해 로그로만 남긴다 (DEV-268).
    // 계측 단계이므로 드롭하지 않는다 — 프롬프트가 1차 차단하고, 여기서 누수율을 관측한다.
    // 질문 원문은 LLM 생성 콘텐츠라 capture-content 활성 시에만 남긴다 (NFR-06). 표현 자체는 일반 어구라 항상 남긴다.
    int logPremisePhrasing(List<QuizCommand> quizzes) {
        int flagged = 0;
        for (QuizCommand quiz : quizzes) {
            List<String> phrases = McqPremisePolicy.findPremisePhrases(quiz.question());
            if (phrases.isEmpty()) {
                continue;
            }
            flagged++;
            if (captureContent) {
                log.warn("객관식 전제 표현 문항 감지 (드롭 안 함) [표현={}, 질문={}]", phrases, quiz.question());
            } else {
                log.warn("객관식 전제 표현 문항 감지 (드롭 안 함) [표현={}]", phrases);
            }
        }
        return flagged;
    }

    // 스키마가 개수를 강제하지 못하므로 여기서 정제한다 — 불량 문항은 드롭, 상한 초과는 절단.
    // 정제 후 남은 문항은 서비스단 requireValidChoices 불변식(전 문항 유효)을 통과한다.
    // 빈 배열·거절 안내 문항은 "출제 불가" 선언으로 보고 NotQuizzableSourceException(NOT_QUIZZABLE_SOURCE·재시도 무의미),
    // 구조 불량으로 전부 드롭되면 NoValidQuizException(AI_ERROR·재시도 가능) — 두 실패의 사유 코드가 다르다 (DEV-568).
    // 입력이 빈 경우(EMPTY_CONTENT)와는 구분한다 — 입력은 있었으나 모델이 출제를 거절한 것이다 (DEV-598).
    public static List<QuizCommand> sanitize(List<QuizCommand> quizzes) {
        if (quizzes == null) {
            throw new NoValidQuizException();
        }
        if (quizzes.isEmpty()) {
            throw new NotQuizzableSourceException();
        }
        List<QuizCommand> content = quizzes.stream()
                .filter(quiz -> !RefusalQuizPolicy.isRefusal(quiz))
                .toList();
        if (content.size() < quizzes.size()) {
            log.warn("생성 거절 안내 문항 드롭 [dropped={}, remaining={}]", quizzes.size() - content.size(), content.size());
        }
        if (content.isEmpty()) {
            throw new NotQuizzableSourceException();
        }
        List<QuizCommand> valid = content.stream()
                .filter(QuizCommand::isValid)
                .filter(quiz -> quiz.choices().size() == CHOICE_COUNT && quiz.hasValidChoices())
                .limit(MAX_QUIZ_COUNT)
                .toList();
        if (valid.isEmpty()) {
            throw new NoValidQuizException();
        }
        return valid;
    }
}
