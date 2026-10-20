package kr.moondeuk.api.review.generation.application.staged;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

import java.util.List;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import kr.moondeuk.api.review.generation.exception.QuizJsonParseException;
import kr.moondeuk.api.review.generation.infrastructure.ai.LlmSchemas;
import kr.moondeuk.api.review.generation.domain.staged.ChunkOutcome.FilterVerdict;

// LLM 필터 판정 응답 파서 — ConceptJson 과 같은 관대 규칙: 항목 구조 위반은 그 항목만 버리고, JSON 자체가 깨지면 예외(청크 FAILED).
class StagedJsonTest {

    private final StagedJson json = new StagedJson();

    @Nested
    class 필터_판정 {

        @Test
        void 판정_배열을_읽는다() {
            // given
            String body = """
                    {"verdicts":[{"quiz":1,"keep":true,"reason":"ok","score":90},{"quiz":2,"keep":false,"reason":"A5","score":"높음"}]}
                    """;

            // when
            List<FilterVerdict> verdicts = json.parseFilterVerdicts(body);

            // then — score 가 정수가 아니면 null, overflow 는 파서가 정하지 않는다(false)
            assertThat(verdicts).extracting(FilterVerdict::quiz, FilterVerdict::keep, FilterVerdict::reason,
                            FilterVerdict::score, FilterVerdict::overflow)
                    .containsExactly(tuple(1, true, "ok", 90, false), tuple(2, false, "A5", null, false));
        }

        @Test
        void 구조가_틀린_항목만_버린다() {
            // given — quiz 가 정수 아님 / keep 이 불리언 아님 / 정상(reason 없음)
            String body = """
                    {"verdicts":[{"quiz":"x","keep":true},{"quiz":3,"keep":"yes"},{"quiz":4,"keep":true}]}
                    """;

            // when
            List<FilterVerdict> verdicts = json.parseFilterVerdicts(body);

            // then — reason 이 없으면 빈 문자열
            assertThat(verdicts).extracting(FilterVerdict::quiz, FilterVerdict::keep, FilterVerdict::reason)
                    .containsExactly(tuple(4, true, ""));
        }

        @Test
        void JSON_이_깨지면_예외() {
            // when & then
            assertThatThrownBy(() -> json.parseFilterVerdicts("{")).isInstanceOf(QuizJsonParseException.class);
            assertThatThrownBy(() -> json.parseFilterVerdicts("[]")).isInstanceOf(QuizJsonParseException.class);
        }
    }

    @Nested
    class 스키마 {

        @Test
        void 스키마에_quiz_keep_reason_score_가_필수다() {
            // given & when & then
            assertThat(LlmSchemas.QUIZ_FILTER_SCHEMA)
                    .contains("\"required\": [\"quiz\", \"keep\", \"reason\", \"score\"]")
                    .contains("\"required\": [\"verdicts\"]")
                    .contains("\"additionalProperties\": false");
        }
    }
}
