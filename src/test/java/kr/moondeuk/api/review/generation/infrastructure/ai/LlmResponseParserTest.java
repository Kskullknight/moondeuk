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

    // 전사(DEV-597) — 페이지마다 state·content 를 받아 전사됨(SUCCESS) 페이지만 <<<PAGE>>> 구분자를 붙여 잇는다.
    // JSON 이 깨지거나 최상위 구조가 어긋나면 content 값만 전부 뽑아 쓰는 폴백, 항목 하나의 위반은 그 항목만 버린다. 예외는 던지지 않는다.
    @Nested
    class 전사 {

        @Test
        void 전사_스키마는_상태_3종을_열거하고_Bedrock_미지원_배열_제약이_없다() {
            // when & then
            assertThat(LlmSchemas.TRANSCRIPTION_SCHEMA)
                    .contains("\"SUCCESS\"", "\"UNREADABLE\"", "\"NO_CONTENT\"")
                    .contains("\"additionalProperties\": false")
                    .doesNotContain("maxItems").doesNotContain("minItems");
            // 워크벤치 전용 — 같은 구조에 page 를 필수로 더한다
            assertThat(LlmSchemas.TRANSCRIPTION_PAGED_SCHEMA)
                    .contains("\"page\"", "\"required\": [\"page\", \"state\", \"content\"]")
                    .doesNotContain("maxItems").doesNotContain("minItems");
        }

        @Nested
        class 정상_응답 {

            @Test
            void 전사됨_페이지만_구분자를_붙여_빈_줄로_잇고_상태별_개수를_센다() {
                // given
                String json = """
                        {"pages": [
                          {"state": "SUCCESS", "content": "# TCP"},
                          {"state": "UNREADABLE", "content": ""},
                          {"state": "SUCCESS", "content": "## 흐름 제어"},
                          {"state": "NO_CONTENT", "content": ""}
                        ]}
                        """;

                // when
                LlmResponseParser.ParsedTranscription result = parser.parseTranscription(json, "end_turn");

                // then
                assertThat(result.text()).isEqualTo("<<<PAGE>>>\n# TCP\n\n<<<PAGE>>>\n## 흐름 제어");
                assertThat(result.pageCount()).isEqualTo(4);
                assertThat(result.unreadableCount()).isEqualTo(1);
                assertThat(result.noContentCount()).isEqualTo(1);
                assertThat(result.emptySuccessCount()).isZero();
                assertThat(result.invalidCount()).isZero();
                assertThat(result.fallback()).isFalse();
            }

            @Test
            void 내용이_비어_있는_전사됨_페이지는_버리고_따로_센다() {
                // given
                String json = """
                        {"pages": [
                          {"state": "SUCCESS", "content": "  \\n "},
                          {"state": "SUCCESS", "content": "본문"}
                        ]}
                        """;

                // when
                LlmResponseParser.ParsedTranscription result = parser.parseTranscription(json, "end_turn");

                // then
                assertThat(result.text()).isEqualTo("<<<PAGE>>>\n본문");
                assertThat(result.emptySuccessCount()).isEqualTo(1);
            }

            @Test
            void 전사됨이_아닌_페이지의_content_는_내용이_있어도_버린다() {
                // given
                String json = """
                        {"pages": [
                          {"state": "UNREADABLE", "content": "글자를 알아볼 수 없습니다"},
                          {"state": "SUCCESS", "content": "본문"}
                        ]}
                        """;

                // when
                LlmResponseParser.ParsedTranscription result = parser.parseTranscription(json, "end_turn");

                // then
                assertThat(result.text()).isEqualTo("<<<PAGE>>>\n본문");
            }

            @Test
            void 전사됨_페이지는_응답_위치를_함께_남긴다() {
                // given — 판독 불가·빈 페이지 항목도 위치를 센다
                String json = """
                        {"pages": [
                          {"state": "SUCCESS", "content": "1쪽"},
                          {"state": "NO_CONTENT", "content": ""},
                          {"state": "SUCCESS", "content": "3쪽"}
                        ]}
                        """;

                // when
                LlmResponseParser.ParsedTranscription result = parser.parseTranscription(json, "end_turn");

                // then
                assertThat(result.pages()).extracting(LlmResponseParser.TranscribedPage::position).containsExactly(1, 3);
            }

            @Test
            void 항목에_page_가_있으면_위치_대신_그_번호를_쓴다() {
                // given — 모델이 빈 2쪽 항목을 아예 빼먹었다
                String json = """
                        {"pages": [
                          {"page": 1, "state": "SUCCESS", "content": "1쪽"},
                          {"page": 3, "state": "SUCCESS", "content": "3쪽"},
                          {"page": 4, "state": "SUCCESS", "content": "4쪽"}
                        ]}
                        """;

                // when
                LlmResponseParser.ParsedTranscription result = parser.parseTranscription(json, "end_turn");

                // then — 운영 text 는 그대로(번호 없는 구분자)
                assertThat(result.pages()).extracting(LlmResponseParser.TranscribedPage::position).containsExactly(1, 3, 4);
                assertThat(result.text()).isEqualTo("<<<PAGE>>>\n1쪽\n\n<<<PAGE>>>\n3쪽\n\n<<<PAGE>>>\n4쪽");
            }

            @Test
            void page_가_빠지거나_증가하지_않으면_응답_위치로_되돌린다() {
                // given
                String missing = """
                        {"pages": [
                          {"page": 1, "state": "SUCCESS", "content": "가"},
                          {"state": "SUCCESS", "content": "나"}
                        ]}
                        """;
                String decreasing = """
                        {"pages": [
                          {"page": 3, "state": "SUCCESS", "content": "가"},
                          {"page": 2, "state": "SUCCESS", "content": "나"}
                        ]}
                        """;

                // when & then
                assertThat(parser.parseTranscription(missing, "end_turn").pages())
                        .extracting(LlmResponseParser.TranscribedPage::position).containsExactly(1, 2);
                assertThat(parser.parseTranscription(decreasing, "end_turn").pages())
                        .extracting(LlmResponseParser.TranscribedPage::position).containsExactly(1, 2);
            }

            @Test
            void 빈_pages_는_빈_문자열이고_폴백이_아니다() {
                // when
                LlmResponseParser.ParsedTranscription result = parser.parseTranscription("{\"pages\": []}", "end_turn");

                // then
                assertThat(result.text()).isEmpty();
                assertThat(result.pageCount()).isZero();
                assertThat(result.fallback()).isFalse();
            }
        }

        @Nested
        class 항목_위반 {

            @Test
            void 구조가_어긋난_항목만_버리고_나머지는_쓴다() {
                // given — 객체 아님 / state 숫자 / 3종 외 state / content null / content 숫자
                String json = """
                        {"pages": [
                          "문자열 항목",
                          {"state": 1, "content": "숫자 상태"},
                          {"state": "DONE", "content": "모르는 상태"},
                          {"state": "SUCCESS", "content": null},
                          {"state": "SUCCESS", "content": 3},
                          {"state": "SUCCESS", "content": "남는 본문"}
                        ]}
                        """;

                // when
                LlmResponseParser.ParsedTranscription result = parser.parseTranscription(json, "end_turn");

                // then
                assertThat(result.text()).isEqualTo("<<<PAGE>>>\n남는 본문");
                assertThat(result.pageCount()).isEqualTo(6);
                assertThat(result.invalidCount()).isEqualTo(5);
                assertThat(result.fallback()).isFalse();
            }
        }

        @Nested
        class 폴백 {

            @Test
            void 출력_상한에_잘린_JSON은_잘린_마지막_값까지_content_를_전부_뽑아_잇는다() {
                // given — state 는 무시하고 빈 값만 버린다
                String truncated = """
                        {"pages":[{"state":"SUCCESS","content":"첫 줄\\n둘째 \\"인용\\""},\
                        {"state":"NO_CONTENT","content":""},\
                        {"state":"SUCCESS","content":"흐름 제어는 슬라이딩 윈""";

                // when
                LlmResponseParser.ParsedTranscription result = parser.parseTranscription(truncated, "max_tokens");

                // then
                assertThat(result.text())
                        .isEqualTo("<<<PAGE>>>\n첫 줄\n둘째 \"인용\"\n\n<<<PAGE>>>\n흐름 제어는 슬라이딩 윈");
                assertThat(result.fallback()).isTrue();
                assertThat(result.pageCount()).isEqualTo(3);
            }

            // 출력 상한(16,384 토큰)에 잘린 응답은 수만 자다 — 반복마다 재귀하는 정규식은 수천 자에서 StackOverflowError 가 났다(prod 2026-10-09~11)
            @Test
            void 수만_자_content_도_스택_넘침_없이_뽑는다() {
                // given — 평문 6만 자, 이스케이프 2만 개, 절단된 마지막 값 세 가지
                String plain = "가나다라 abc ".repeat(6_000);
                String escaped = "줄\\n".repeat(20_000);
                String longPages = "{\"pages\":[{\"state\":\"SUCCESS\",\"content\":\"" + plain + "\"},"
                        + "{\"state\":\"SUCCESS\",\"content\":\"" + escaped + "\"},"
                        + "{\"state\":\"SUCCESS\",\"content\":\"" + plain;

                // when
                LlmResponseParser.ParsedTranscription result = parser.parseTranscription(longPages, "max_tokens");

                // then
                assertThat(result.fallback()).isTrue();
                assertThat(result.pageCount()).isEqualTo(3);
                assertThat(result.text())
                        .isEqualTo("<<<PAGE>>>\n" + plain + "\n\n<<<PAGE>>>\n" + "줄\n".repeat(20_000)
                                + "\n\n<<<PAGE>>>\n" + plain);
            }

            @Test
            void 유니코드_이스케이프를_복원한다() {
                // given
                String truncated = "{\"pages\":[{\"state\":\"SUCCESS\",\"content\":\"\\uAC00\\uB098";

                // when
                LlmResponseParser.ParsedTranscription result = parser.parseTranscription(truncated, "max_tokens");

                // then
                assertThat(result.text()).isEqualTo("<<<PAGE>>>\n가나");
            }

            @Test
            void 잘린_값이_미완성_이스케이프로_끝나면_그_조각만_버린다() {
                // given
                String danglingBackslash = "{\"pages\":[{\"state\":\"SUCCESS\",\"content\":\"본문\\";
                String partialUnicode = "{\"pages\":[{\"state\":\"SUCCESS\",\"content\":\"본문\\uAC";

                // when
                String first = parser.parseTranscription(danglingBackslash, "max_tokens").text();
                String second = parser.parseTranscription(partialUnicode, "max_tokens").text();

                // then
                assertThat(first).isEqualTo("<<<PAGE>>>\n본문");
                assertThat(second).isEqualTo("<<<PAGE>>>\n본문");
            }

            @Test
            void 최상위_구조가_어긋나면_content_를_뽑아_쓴다() {
                // given — pages 없음 / pages null / pages 가 객체 / 최상위가 배열
                List<String> responses = List.of(
                        "{\"result\": [{\"state\": \"SUCCESS\", \"content\": \"본문\"}]}",
                        "{\"pages\": null, \"content\": \"본문\"}",
                        "{\"pages\": {\"state\": \"SUCCESS\", \"content\": \"본문\"}}",
                        "[{\"state\": \"SUCCESS\", \"content\": \"본문\"}]");

                for (String response : responses) {
                    // when
                    LlmResponseParser.ParsedTranscription result = parser.parseTranscription(response, "end_turn");

                    // then
                    assertThat(result.text()).as(response).isEqualTo("<<<PAGE>>>\n본문");
                    assertThat(result.fallback()).as(response).isTrue();
                }
            }

            @Test
            void content_가_하나도_없으면_빈_문자열이다() {
                // when
                LlmResponseParser.ParsedTranscription result = parser.parseTranscription("평문 응답", "end_turn");

                // then
                assertThat(result.text()).isEmpty();
                assertThat(result.pageCount()).isZero();
                assertThat(result.fallback()).isTrue();
            }
        }
    }
}
