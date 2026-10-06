package kr.moondeuk.api.review.generation.infrastructure.ai;

import kr.moondeuk.api.review.generation.application.dto.ConceptExtraction;
import kr.moondeuk.api.review.generation.application.dto.SegmentImportance;
import kr.moondeuk.api.review.generation.exception.NotQuizzableSourceException;
import kr.moondeuk.api.review.generation.exception.QuizJsonParseException;
import kr.moondeuk.api.review.quiz.domain.QuizCommand;
import kr.moondeuk.api.review.quiz.exception.NoValidQuizException;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

// 벤더(Bedrock·OpenAI)가 공유하는 구조화 응답 JSON 파싱 — 응답 모양(텍스트 블록 추출)은 각 클라이언트 몫이고 여기는 JSON 문자열부터
class LlmResponseParserTest {

    private final LlmResponseParser parser = new LlmResponseParser(false);

    private static QuizCommand quiz(String question, String answer, List<String> choices) {
        return new QuizCommand(question, answer, choices);
    }

    private static QuizCommand validQuiz(int index) {
        return quiz("질문 " + index, "정답 " + index,
                List.of("정답 " + index, "오답A" + index, "오답B" + index, "오답C" + index));
    }

    @Test
    void 스키마에_Bedrock_미지원_배열_제약_키워드가_없다() {
        assertThat(LlmSchemas.QUIZZES_SCHEMA).doesNotContain("maxItems").doesNotContain("minItems");
        assertThat(LlmSchemas.CONCEPT_SCHEMA).contains("\"additionalProperties\": false");
        assertThat(LlmSchemas.IMPORTANCE_SCHEMA).contains("\"additionalProperties\": false");
    }

    @Nested
    class 퀴즈 {

        @Test
        void 퀴즈_JSON을_파싱하고_불량_문항_수와_전제_표현_수를_함께_돌려준다() {
            String json = """
                    {"quizzes": [
                      {"question": "다음 중 옳은 것은?", "answer": "A", "choices": ["A", "B", "C", "D"]},
                      {"question": "보기 셋", "answer": "A", "choices": ["A", "B", "C"]},
                      {"question": "정상 질문", "answer": "B", "choices": ["A", "B", "C", "D"]}
                    ]}
                    """;

            LlmResponseParser.ParsedQuizzes result = parser.parseQuizzes(json, "end_turn");

            assertThat(result.quizzes()).extracting(QuizCommand::question).containsExactly("다음 중 옳은 것은?", "정상 질문");
            assertThat(result.droppedCount()).isEqualTo(1);
            assertThat(result.premiseFlaggedCount()).isEqualTo(1);
        }

        @Test
        void JSON이_아니면_중단_사유를_담은_파싱_예외다() {
            assertThatThrownBy(() -> parser.parseQuizzes("{\"quizzes\": [", "max_tokens"))
                    .isInstanceOf(QuizJsonParseException.class)
                    .hasMessageContaining("max_tokens");
        }

        @Test
        void quizzes_키가_없으면_NoValidQuiz_예외다() {
            assertThatThrownBy(() -> parser.parseQuizzes("{\"other\": 1}", "end_turn"))
                    .isInstanceOf(NoValidQuizException.class);
        }
    }

    @Nested
    class sanitize {

        @Test
        void 보기_4개가_아닌_문항은_제외한다() {
            QuizCommand threeChoices = quiz("질문", "정답", List.of("정답", "오답A", "오답B"));
            QuizCommand valid = validQuiz(1);

            assertThat(LlmResponseParser.sanitize(List.of(threeChoices, valid))).containsExactly(valid);
        }

        @Test
        void 정답이_보기에_없는_문항은_제외한다() {
            QuizCommand answerNotInChoices = quiz("질문", "정답", List.of("오답A", "오답B", "오답C", "오답D"));
            QuizCommand valid = validQuiz(1);

            assertThat(LlmResponseParser.sanitize(List.of(answerNotInChoices, valid))).containsExactly(valid);
        }

        @Test
        void 삼십_문항_초과분은_절단한다() {
            List<QuizCommand> thirtyFive = IntStream.rangeClosed(1, 35).mapToObj(LlmResponseParserTest::validQuiz).toList();

            List<QuizCommand> result = LlmResponseParser.sanitize(thirtyFive);

            assertThat(result).hasSize(30);
            assertThat(result.get(0).question()).isEqualTo("질문 1");
            assertThat(result.get(29).question()).isEqualTo("질문 30");
        }

        @Test
        void 정확히_삼십_문항은_잘리지_않는다() {
            List<QuizCommand> thirty = IntStream.rangeClosed(1, 30).mapToObj(LlmResponseParserTest::validQuiz).toList();

            assertThat(LlmResponseParser.sanitize(thirty)).hasSize(30);
        }

        @Test
        void 유효한_문항이_하나도_없으면_NoValidQuiz예외를_던진다() {
            QuizCommand invalid = quiz("질문", "정답", List.of("오답A", "오답B", "오답C", "오답D"));

            assertThatThrownBy(() -> LlmResponseParser.sanitize(List.of(invalid)))
                    .isInstanceOf(NoValidQuizException.class);
        }

        // DEV-568 — 모델이 "학습할 내용 없음"을 선언하는 채널: 빈 배열. NOT_QUIZZABLE_SOURCE(재시도 무의미)로 분류돼야 하므로
        // 구조 불량(NoValidQuiz·재시도 가능)과도, 입력이 빈 경우(EMPTY_CONTENT)와도 다른 예외를 던진다 (DEV-598).
        @Test
        void 모델이_빈_배열을_반환하면_NotQuizzableSource예외를_던진다() {
            assertThatThrownBy(() -> LlmResponseParser.sanitize(List.of()))
                    .isInstanceOf(NotQuizzableSourceException.class);
        }

        @Test
        void 거절_안내_문항만_있으면_NotQuizzableSource예외를_던진다() {
            // 관측 사례(DEV-568) — 거절 안내가 유효한 4지선다 구조로 나와 구조 검증을 통과했다.
            QuizCommand refusal = quiz(
                    "학습 자료에서 추출할 수 있는 핵심 개념이 없어 문제를 만들 수 없습니다. 유효한 자료를 제공해 주세요.",
                    "유효한 자료 없음",
                    List.of("방향 오류", "정상 스캔 필요", "유효한 자료 없음", "텍스트 인식 불가"));

            assertThatThrownBy(() -> LlmResponseParser.sanitize(List.of(refusal)))
                    .isInstanceOf(NotQuizzableSourceException.class);
        }

        @Test
        void 거절_안내_문항은_드롭하고_정상_문항만_남긴다() {
            QuizCommand refusal = quiz("자료가 부족해 문제를 생성할 수 없습니다.", "유효한 자료 없음",
                    List.of("유효한 자료 없음", "A", "B", "C"));
            QuizCommand valid = validQuiz(1);

            assertThat(LlmResponseParser.sanitize(List.of(refusal, valid))).containsExactly(valid);
        }
    }

    @Nested
    class 중요도 {

        @Test
        void 세그먼트_번호_순으로_정렬하고_없는_번호는_0_범위_밖_번호는_무시한다() {
            String json = """
                    {"segments": [
                      {"segment": 3, "weight": 7, "reason": "셋"},
                      {"segment": 1, "weight": 2, "reason": null},
                      {"segment": 9, "weight": 5, "reason": "범위 밖"}
                    ]}
                    """;

            List<SegmentImportance> result = parser.parseImportance(json, 3, "end_turn");

            assertThat(result).extracting(SegmentImportance::segment).containsExactly(1, 2, 3);
            assertThat(result).extracting(SegmentImportance::weight).containsExactly(2, 0, 7);
            assertThat(result).extracting(SegmentImportance::reason).containsExactly("", "", "셋");
        }

        @Test
        void JSON이_아니면_파싱_예외다() {
            assertThatThrownBy(() -> parser.parseImportance("nope", 2, "max_tokens"))
                    .isInstanceOf(QuizJsonParseException.class)
                    .hasMessageContaining("max_tokens");
        }
    }

    @Nested
    class 개념 {

        @Test
        void 빈_개념은_버리고_공백은_다듬으며_학습_목표가_없으면_빈_문자열이다() {
            String json = """
                    {"learningGoal": null, "concepts": [" A: a ", "", null, "B: b"]}
                    """;

            ConceptExtraction result = parser.parseConcepts(json, "end_turn");

            assertThat(result.learningGoal()).isEmpty();
            assertThat(result.concepts()).containsExactly("A: a", "B: b");
        }

        @Test
        void JSON이_아니면_파싱_예외다() {
            assertThatThrownBy(() -> parser.parseConcepts("{", "end_turn"))
                    .isInstanceOf(QuizJsonParseException.class);
        }
    }

    @Nested
    class 폴더_제목 {

        @Test
        void title_키를_문자열로_돌려주고_없으면_빈_문자열이다() {
            assertThat(parser.parseFolderTitle("{\"title\": \"운영체제 프로세스 관리\"}", "end_turn"))
                    .isEqualTo("운영체제 프로세스 관리");
            assertThat(parser.parseFolderTitle("{}", "end_turn")).isEmpty();
        }

        @Test
        void JSON이_아니면_중단_사유를_담은_파싱_예외다() {
            assertThatThrownBy(() -> parser.parseFolderTitle("{\"title\": ", "max_tokens"))
                    .isInstanceOf(QuizJsonParseException.class)
                    .hasMessageContaining("max_tokens");
        }
    }
}
