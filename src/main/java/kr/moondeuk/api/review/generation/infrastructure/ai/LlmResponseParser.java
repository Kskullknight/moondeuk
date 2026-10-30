package kr.moondeuk.api.review.generation.infrastructure.ai;

import com.fasterxml.jackson.core.json.JsonReadFeature;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectReader;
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
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

// 벤더 공용 구조화 응답 파서 — LLM 이 돌려준 JSON 문자열을 DTO 로 바꾸고 퀴즈는 정제(sanitize)한다.
// 응답에서 텍스트 블록을 꺼내는 일은 벤더 응답 모양에 묶여 있어 각 클라이언트(Bedrock·OpenAI)가 맡고, 여기는 JSON 부터 본다.
// 빈이 아니다 — 클라이언트가 capture-content 설정으로 직접 만든다(테스트 생성자 호환).
@Slf4j
public class LlmResponseParser {

    static final int MAX_QUIZ_COUNT = 30;
    static final int CHOICE_COUNT = 4;
    // 전사 페이지 구분자(DEV-597) — 모델이 아니라 파서가 전사됨 페이지 앞마다 붙인다
    static final String PAGE_DELIMITER = "<<<PAGE>>>";
    private static final Pattern PAGE_SPLIT = Pattern.compile("(?m)^" + Pattern.quote(PAGE_DELIMITER) + "[ \\t]*\\r?\\n?");
    private static final Set<String> TRANSCRIPTION_STATES = Set.of("SUCCESS", "UNREADABLE", "NO_CONTENT");
    // "content" 키 뒤 문자열 값 — 닫는 따옴표 또는 입력 끝(절단)까지. 끝에 홀로 남은 \ 도 잡아 trimDanglingEscape 가 처리한다.
    // 값 본문은 `[^"\\]*+(?:\\.[^"\\]*+)*+` 꼴(unrolled loop + possessive) — `(?:[^"\\]|\\.)*` 는 Java 정규식이 글자마다 재귀해
    // 출력 상한에 잘린 수만 자 응답에서 StackOverflowError 가 났다(prod 2026-10-09~11, DEV-613). 매칭 의미는 같다.
    private static final Pattern TRANSCRIPTION_CONTENT =
            Pattern.compile("\"content\"\\s*:\\s*\"([^\"\\\\]*+(?:\\\\.[^\"\\\\]*+)*+\\\\?)(?:\"|\\z)", Pattern.DOTALL);

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final ObjectReader lenientReader = objectMapper.reader().with(JsonReadFeature.ALLOW_UNESCAPED_CONTROL_CHARS);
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

    // 전사(DEV-597) 결과 — text 는 전사됨 페이지를 구분자와 함께 이은 학습 소스, 나머지는 관측(로그·스팬 태그)용 개수.
    // pageCount 는 응답 항목 수(폴백이면 뽑아낸 content 값 수), fallback 은 JSON 이 깨졌거나 최상위 구조가 어긋나 content 만 뽑았는지.
    // pages 는 text 에 이어 붙인 전사됨 페이지와 그 응답 위치 — 워크벤치가 창 시작 페이지에 더해 실제 쪽수를 붙인다(text 는 그대로).
    public record ParsedTranscription(String text, int pageCount, int unreadableCount, int noContentCount,
                                      int emptySuccessCount, int invalidCount, boolean fallback,
                                      List<TranscribedPage> pages) {
        public ParsedTranscription {
            pages = pages == null ? List.of() : List.copyOf(pages);
        }

        public static ParsedTranscription empty() {
            return new ParsedTranscription("", 0, 0, 0, 0, 0, false, List.of());
        }
    }

    // 전사됨 페이지 하나 — position 은 첨부 PDF 안 1-base 페이지 번호. 응답 항목에 page 가 있고 믿을 만하면 그 값, 아니면 응답 pages 배열
    // 안 위치(판독 불가·빈 페이지 항목도 센다 — 모델이 항목 자체를 빼먹으면 밀린다). 폴백이면 뽑아낸 content 값 순서
    public record TranscribedPage(int position, String content) {
    }

    // 워크벤치 전사 결과 — pages 는 전사됨 페이지, entries 는 응답 항목 수(판독 불가·빈 페이지 포함, 모르면 -1). 첨부한 페이지 수보다
    // entries 가 적으면 모델이 페이지를 통째로 건너뛴 것이라 쪽수를 믿을 수 없다(호출자가 쪽별로 다시 전사한다)
    public record TranscribedDocument(List<TranscribedPage> pages, int entries) {
        public TranscribedDocument {
            pages = pages == null ? List.of() : List.copyOf(pages);
        }
    }

    // 전사(DEV-597) JSON {pages:[{state, content}]} → 전사됨(SUCCESS) 페이지만 PAGE_DELIMITER 를 붙여 빈 줄로 잇는다.
    // 예외를 던지지 않는다 — 출력 상한 절단 등으로 JSON 이 깨지거나 최상위 구조가 어긋나면 content 값만 전부 뽑아 쓰고(폴백),
    // 항목 하나의 구조 위반은 그 항목만 버린다. 아무것도 남지 않으면 빈 문자열(호출자가 빈 창으로 처리).
    public ParsedTranscription parseTranscription(String json, String finishReason) {
        JsonNode root;
        try {
            root = objectMapper.readTree(json);
        } catch (Exception e) {
            return fallbackTranscription(json, finishReason, "syntax");
        }
        JsonNode pages = root == null ? null : root.get("pages");
        if (root == null || !root.isObject() || pages == null || !pages.isArray()) {
            return fallbackTranscription(json, finishReason, "structure");
        }

        List<TranscribedPage> contents = new ArrayList<>();
        int unreadable = 0;
        int noContent = 0;
        int emptySuccess = 0;
        int invalid = 0;
        int position = 0;
        List<Integer> declared = new ArrayList<>();
        for (JsonNode page : pages) {
            position++;
            JsonNode number = page.get("page");
            declared.add(number != null && number.isIntegralNumber() ? number.intValue() : null);
            JsonNode state = page.get("state");
            JsonNode content = page.get("content");
            if (!page.isObject() || state == null || !state.isTextual() || !TRANSCRIPTION_STATES.contains(state.asText())
                    || content == null || !content.isTextual()) {
                invalid++;
                continue;
            }
            switch (state.asText()) {
                case "UNREADABLE" -> unreadable++;
                case "NO_CONTENT" -> noContent++;
                default -> {
                    if (content.asText().isBlank()) {
                        emptySuccess++;
                    } else {
                        contents.add(new TranscribedPage(position, content.asText()));
                    }
                }
            }
        }
        if (unreadable > 0) {
            log.warn("전사 판독 불가 페이지 제외 [unreadable={}, pages={}]", unreadable, pages.size());
        }
        if (noContent > 0) {
            log.info("전사 학습 내용 없음 페이지 제외 [noContent={}, pages={}]", noContent, pages.size());
        }
        if (emptySuccess > 0) {
            log.warn("전사됨인데 내용이 빈 페이지 제외 [emptySuccess={}, pages={}]", emptySuccess, pages.size());
        }
        if (invalid > 0) {
            log.warn("전사 응답 항목 구조 위반 제외 [invalid={}, pages={}]", invalid, pages.size());
        }
        return new ParsedTranscription(joinPages(contents), pages.size(), unreadable, noContent, emptySuccess,
                invalid, false, withDeclaredPages(contents, declared));
    }

    // 폴백 — "content" 키 뒤 문자열 값을 전부 뽑는다(닫는 따옴표 없이 끝난 마지막 값 포함). state 는 짝짓지 않는다:
    // 전사됨이 아니면 content 를 빈 문자열로 내도록 지시하므로 빈 값을 버리는 것으로 갈음한다. 원문은 로그에 남기지 않는다(NFR-06).
    private ParsedTranscription fallbackTranscription(String json, String finishReason, String cause) {
        Matcher matcher = TRANSCRIPTION_CONTENT.matcher(json);
        List<TranscribedPage> contents = new ArrayList<>();
        int extracted = 0;
        while (matcher.find()) {
            extracted++;
            String content = unescapeJsonString(trimDanglingEscape(matcher.group(1)));
            if (!content.isBlank()) {
                contents.add(new TranscribedPage(extracted, content));
            }
        }
        log.warn("전사 응답 JSON 파싱 실패, content 추출 폴백 [사유: {}, 중단 사유: {}, 응답 길이: {}, 추출 수: {}]",
                cause, finishReason, json.length(), extracted);
        return new ParsedTranscription(joinPages(contents), extracted, 0, 0, 0, 0, true, contents);
    }

    private static String joinPages(List<TranscribedPage> contents) {
        return contents.stream()
                .map(page -> PAGE_DELIMITER + "\n" + page.content())
                .collect(Collectors.joining("\n\n"));
    }

    // 항목마다 page(첨부 PDF 안 번호, TRANSCRIPTION_PAGED_SCHEMA)가 있으면 위치 대신 그 번호를 쓴다 — 모델이 빈 페이지 항목을 빼먹어도
    // 쪽수가 밀리지 않는다. 하나라도 없거나 1 미만이거나 증가하지 않으면 믿지 않고 응답 위치를 그대로 쓴다
    private static List<TranscribedPage> withDeclaredPages(List<TranscribedPage> contents, List<Integer> declared) {
        int previous = 0;
        for (Integer page : declared) {
            if (page == null || page <= previous) {
                return contents;
            }
            previous = page;
        }
        return contents.stream()
                .map(page -> new TranscribedPage(declared.get(page.position() - 1), page.content()))
                .toList();
    }

    // transcribeDocument 결과(text)를 다시 페이지로 — 구분자 순서를 위치로 쓴다(빠진 페이지 위치는 알 수 없다). 구분자가 없으면
    // 전체가 1쪽. LlmClient 기본 구현(전사본만 돌려주는 클라이언트)용
    public static List<TranscribedPage> pagesOf(String text) {
        if (text == null || text.isBlank()) {
            return List.of();
        }
        List<TranscribedPage> pages = new ArrayList<>();
        for (String part : PAGE_SPLIT.split(text, -1)) {
            if (!part.isBlank()) {
                pages.add(new TranscribedPage(pages.size() + 1, part.strip()));
            }
        }
        return List.copyOf(pages);
    }

    // 잘린 값이 미완성 이스케이프(홀로 남은 역슬래시 또는 16진 4자리가 덜 온 유니코드 이스케이프)로 끝나면 그 조각만 잘라낸다
    private static String trimDanglingEscape(String raw) {
        int last = raw.lastIndexOf('\\');
        if (last < 0) {
            return raw;
        }
        int runStart = last;
        while (runStart > 0 && raw.charAt(runStart - 1) == '\\') {
            runStart--;
        }
        if ((last - runStart + 1) % 2 == 0) {
            return raw;
        }
        String tail = raw.substring(last + 1);
        if (tail.isEmpty() || (tail.charAt(0) == 'u' && tail.length() < 5)) {
            return raw.substring(0, last);
        }
        return raw;
    }

    // JSON 문자열 이스케이프(줄바꿈·따옴표·유니코드 등)를 복원한다. 모델이 제어 문자를 그대로 낸 경우도 받아들이고, 그래도 실패하면 원문 조각을 쓴다
    private String unescapeJsonString(String raw) {
        try {
            return lenientReader.readValue("\"" + raw + "\"", String.class);
        } catch (Exception e) {
            return raw;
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
