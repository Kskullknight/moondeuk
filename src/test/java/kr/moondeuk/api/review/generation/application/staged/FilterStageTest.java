package kr.moondeuk.api.review.generation.application.staged;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

import java.util.ArrayDeque;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import kr.moondeuk.api.review.generation.exception.QuizJsonParseException;
import kr.moondeuk.api.review.generation.infrastructure.ai.LlmConcurrencyLimiter;
import kr.moondeuk.api.review.generation.domain.staged.ChunkOutcome.Concept;
import kr.moondeuk.api.review.generation.domain.staged.ChunkOutcome.FilterVerdict;
import kr.moondeuk.api.review.generation.domain.staged.ChunkOutcome.GeneratedQuiz;
import kr.moondeuk.api.support.FakeLlmClient;
import kr.moondeuk.api.support.StagedPromptsSupport;

// 생성 문항을 요청 필터 프롬프트로 keep/drop 판정 — 결과는 문항 수와 같은 길이·번호 순. 응답에 없는 번호는 keep(fail-open),
// 범위 밖 번호는 무시, 중복 번호는 첫 판정. 문항 0개면 호출 없음.
class FilterStageTest {

    private static final String MODEL = "test.generation-model";
    private static final String DOCUMENT = "TCP 는 연결형 프로토콜이다.";
    private static final List<Concept> CONCEPTS = List.of(new Concept(1, "TCP", "연결형"));

    private FakeLlmClient llmClient;
    private FilterStage stage;
    private StagedPrompts prompts;

    @BeforeEach
    void setUp() {
        llmClient = new FakeLlmClient();
        stage = new FilterStage(llmClient, new LlmConcurrencyLimiter(8));
        prompts = StagedPromptsSupport.realDefaults().defaults();
    }

    @Nested
    class 시스템_프롬프트 {

        @Test
        void 요청의_필터_시스템_프롬프트를_그대로_보낸다() {
            // given — 시스템 프롬프트만 바꾼 요청
            respond("""
                    {"verdicts":[]}
                    """);
            StagedPrompts custom = new StagedPrompts(prompts.transcribeSystem(), prompts.transcribeUser(),
                    prompts.conceptSystem(), prompts.conceptUser(), prompts.generateSystem(), prompts.generateUser(),
                    "SYS-F", prompts.filterUser());

            // when
            stage.run(DOCUMENT, CONCEPTS, quizzes(1), custom, MODEL, 1, null);

            // then
            assertThat(llmClient.structuredSystemPrompts).containsExactly("SYS-F");
        }
    }

    private static GeneratedQuiz quiz(String question) {
        return new GeneratedQuiz(question, "연결형", List.of("연결형", "비연결형", "무상태", "브로드캐스트"), 1, false);
    }

    private static List<GeneratedQuiz> quizzes(int count) {
        List<GeneratedQuiz> list = new java.util.ArrayList<>();
        for (int i = 1; i <= count; i++) {
            list.add(quiz("질문 " + i));
        }
        return list;
    }

    private void respond(String json) {
        llmClient.structuredResponses.put("quiz_filter", new ArrayDeque<>(List.of(json)));
    }

    @Nested
    class 판정_정렬 {

        @Test
        void 문항마다_판정을_번호_순으로_정렬해_돌려준다() {
            // given — 응답 순서가 뒤집혀 있어도
            respond("""
                    {"verdicts":[{"quiz":2,"keep":false,"reason":"A5"},{"quiz":1,"keep":true,"reason":"ok"}]}
                    """);

            // when
            FilterStage.Result result = stage.run(DOCUMENT, CONCEPTS, quizzes(2), prompts, MODEL, 1, null);

            // then
            assertThat(result.verdicts()).extracting(FilterVerdict::quiz, FilterVerdict::keep, FilterVerdict::reason)
                    .containsExactly(tuple(1, true, "ok"), tuple(2, false, "A5"));
            assertThat(result.call().kind()).isEqualTo("filter");
            assertThat(result.call().segment()).isEqualTo(1);
            assertThat(result.call().modelId()).isEqualTo(MODEL);
        }

        @Test
        void 응답에_없는_문항은_keep_판정_누락으로_둔다() {
            // given — 문항 3개, 응답 1개
            respond("""
                    {"verdicts":[{"quiz":1,"keep":false,"reason":"A5"}]}
                    """);

            // when
            FilterStage.Result result = stage.run(DOCUMENT, CONCEPTS, quizzes(3), prompts, MODEL, 1, null);

            // then
            assertThat(result.verdicts()).extracting(FilterVerdict::quiz, FilterVerdict::keep, FilterVerdict::reason)
                    .containsExactly(tuple(1, false, "A5"), tuple(2, true, "판정 누락"), tuple(3, true, "판정 누락"));
        }

        @Test
        void 범위_밖_번호는_무시하고_중복_번호는_첫_판정을_쓴다() {
            // given
            respond("""
                    {"verdicts":[{"quiz":5,"keep":false,"reason":"x"},{"quiz":1,"keep":false,"reason":"first"},
                                 {"quiz":1,"keep":true,"reason":"second"}]}
                    """);

            // when
            FilterStage.Result result = stage.run(DOCUMENT, CONCEPTS, quizzes(1), prompts, MODEL, 1, null);

            // then
            assertThat(result.verdicts()).extracting(FilterVerdict::quiz, FilterVerdict::keep, FilterVerdict::reason)
                    .containsExactly(tuple(1, false, "first"));
        }

        @Test
        void 응답이_깨지면_QuizJsonParseException() {
            // given
            respond("{");

            // when & then
            assertThatThrownBy(() -> stage.run(DOCUMENT, CONCEPTS, quizzes(1), prompts, MODEL, 1, null))
                    .isInstanceOf(QuizJsonParseException.class);
        }
    }

    @Nested
    class 유지_상한 {

        // 개념 1 문항 3개(점수 70·95·80) + 개념 2 문항 1개
        private List<GeneratedQuiz> mixed() {
            return List.of(quiz("질문 1"), quiz("질문 2"), quiz("질문 3"),
                    new GeneratedQuiz("질문 4", "비연결형", List.of("비연결형", "연결형", "무상태", "브로드캐스트"), 2, false));
        }

        @Test
        void 개념당_점수순_상위_M개만_남기고_나머지는_overflow_로_표시한다() {
            // given
            respond("""
                    {"verdicts":[{"quiz":1,"keep":true,"reason":"a","score":70},{"quiz":2,"keep":true,"reason":"b","score":95},
                                 {"quiz":3,"keep":true,"reason":"c","score":80},{"quiz":4,"keep":true,"reason":"d","score":10}]}
                    """);

            // when
            FilterStage.Result result = stage.run(DOCUMENT, CONCEPTS, mixed(), prompts, MODEL, 1, 2);

            // then — 개념 1 은 95·80 유지, 70 은 overflow(사유·점수 유지, keep 만 false); 개념 2 는 1개뿐이라 유지
            assertThat(result.verdicts()).extracting(FilterVerdict::quiz, FilterVerdict::keep, FilterVerdict::overflow,
                            FilterVerdict::reason)
                    .containsExactly(tuple(1, false, true, "a"), tuple(2, true, false, "b"), tuple(3, true, false, "c"),
                            tuple(4, true, false, "d"));
        }

        @Test
        void 탈락_문항은_상한_계산에_들어가지_않고_동점은_생성_순서다() {
            // given — 문항 1 탈락, 2·3 동점 90, 상한 1 → 2 유지·3 overflow
            respond("""
                    {"verdicts":[{"quiz":1,"keep":false,"reason":"x","score":99},{"quiz":2,"keep":true,"reason":"b","score":90},
                                 {"quiz":3,"keep":true,"reason":"c","score":90}]}
                    """);

            // when
            FilterStage.Result result = stage.run(DOCUMENT, CONCEPTS, quizzes(3), prompts, MODEL, 1, 1);

            // then
            assertThat(result.verdicts()).extracting(FilterVerdict::quiz, FilterVerdict::keep, FilterVerdict::overflow)
                    .containsExactly(tuple(1, false, false), tuple(2, true, false), tuple(3, false, true));
        }

        @Test
        void 상한이_없으면_통과_문항을_전부_유지한다() {
            // given
            respond("""
                    {"verdicts":[{"quiz":1,"keep":true,"reason":"a","score":1},{"quiz":2,"keep":true,"reason":"b","score":2}]}
                    """);

            // when
            FilterStage.Result result = stage.run(DOCUMENT, CONCEPTS, quizzes(2), prompts, MODEL, 1, null);

            // then
            assertThat(result.verdicts()).extracting(FilterVerdict::keep).containsExactly(true, true);
            assertThat(result.verdicts()).extracting(FilterVerdict::score).containsExactly(1, 2);
        }
    }

    @Nested
    class 호출 {

        @Test
        void 문항이_없으면_호출하지_않는다() {
            // given & when
            FilterStage.Result result = stage.run(DOCUMENT, CONCEPTS, List.of(), prompts, MODEL, 1, null);

            // then
            assertThat(result.verdicts()).isEmpty();
            assertThat(result.call()).isNull();
            assertThat(llmClient.structuredPrompts).isEmpty();
        }

        @Test
        void 프롬프트에_원문_개념_문항_블록이_치환된다() {
            // given
            respond("""
                    {"verdicts":[]}
                    """);

            // when
            stage.run(DOCUMENT, CONCEPTS, quizzes(2), prompts, MODEL, 1, null);

            // then
            assertThat(llmClient.structuredPrompts).hasSize(1);
            assertThat(llmClient.structuredPrompts.get(0)).startsWith("quiz_filter\n").contains(DOCUMENT)
                    .contains("[1] TCP: 연결형").contains("[문항 1]").contains("[문항 2]").contains("질문: 질문 1")
                    .contains("1. 연결형").contains("4. 브로드캐스트").contains("정답: 연결형")
                    .doesNotContain("{document}").doesNotContain("{concepts}").doesNotContain("{quizzes}");
        }
    }
}
