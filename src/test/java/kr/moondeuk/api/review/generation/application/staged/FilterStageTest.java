package kr.moondeuk.api.review.generation.application.staged;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

import java.util.ArrayDeque;
import java.util.List;
import java.util.Map;
import java.util.Set;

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

    @Nested
    class 탈락_사유_집계 {
        @Test
        void 모델_탈락은_reason_머리의_규칙_ID로_세고_미매칭과_상한_초과는_따로_센다() {
            List<FilterVerdict> verdicts = List.of(
                    new FilterVerdict(1, true, "ok", 90),
                    new FilterVerdict(2, false, "A1: 2번 보기 27자", 40),
                    new FilterVerdict(3, false, "Q3, A5: 질문에 정답 …", 30),
                    new FilterVerdict(4, false, "A1: 정답 23자", 35),
                    new FilterVerdict(5, true, "ok", 80).asOverflow(),
                    new FilterVerdict(6, true, "ok", 70).asUnmatched(),
                    new FilterVerdict(7, false, "사유 없음", 10));

            assertThat(FilterStage.rejectionSummary(verdicts)).isEqualTo("A1=2, Q3=1, A5=1, 기타=1, unmatched=1, overflow=1");
        }

        @Test
        void 탈락이_없으면_빈_문자열이다() {
            assertThat(FilterStage.rejectionSummary(List.of(new FilterVerdict(1, true, "ok", 90)))).isEmpty();
        }
    }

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

        @Test
        void 트랙_조정을_적용한_사용자_프롬프트를_보낸다() {
            // given — 계산 트랙처럼 Q1 제외·Q4 교체(DEV-630)
            respond("""
                    {"verdicts":[]}
                    """);

            // when
            stage.run(DOCUMENT, CONCEPTS, quizzes(1), prompts, MODEL, 1, null, Set.of("Q1"),
                    Map.of("Q4", "Q4. 바꾼 규칙"));

            // then
            assertThat(llmClient.structuredPrompts).singleElement().asString()
                    .doesNotContain("\nQ1. ").contains("\nQ4. 바꾼 규칙\n");
        }
    }

    private static GeneratedQuiz quiz(String question) {
        return quiz(question, 1, true);
    }

    private static GeneratedQuiz quiz(String question, Integer conceptIndex, boolean evidenceMatched) {
        return new GeneratedQuiz(question, "연결형", List.of("연결형", "비연결형", "무상태", "브로드캐스트"), conceptIndex,
                false, "근거", List.of(), evidenceMatched);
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
            return List.of(quiz("질문 1"), quiz("질문 2"), quiz("질문 3"), quiz("질문 4", 2, true));
        }

        @Test
        void 개념당_점수순_상위_M개만_남기고_나머지는_overflow_로_표시한다() {
            // given
            respond("""
                    {"verdicts":[{"quiz":1,"keep":true,"reason":"a","score":70},
                                 {"quiz":2,"keep":true,"reason":"b","score":95},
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
                    {"verdicts":[{"quiz":1,"keep":false,"reason":"x","score":99},
                                 {"quiz":2,"keep":true,"reason":"b","score":90},
                                 {"quiz":3,"keep":true,"reason":"c","score":90}]}
                    """);

            // when
            FilterStage.Result result = stage.run(DOCUMENT, CONCEPTS, quizzes(3), prompts, MODEL, 1, 1);

            // then
            assertThat(result.verdicts()).extracting(FilterVerdict::quiz, FilterVerdict::keep, FilterVerdict::overflow)
                    .containsExactly(tuple(1, false, false), tuple(2, true, false), tuple(3, false, true));
        }

        // 통과 문항이 상한에 못 미치면 개념이 비지 않게 점수순으로 채운다: 규칙 위반(근거 일치) → 근거 미매칭 순
        @Test
        void 통과_문항이_모자라면_규칙_위반_문항을_점수순으로_채운다() {
            respond("""
                    {"verdicts":[{"quiz":1,"keep":false,"reason":"A5: x","score":40},
                                 {"quiz":2,"keep":false,"reason":"Q3: y","score":70},
                                 {"quiz":3,"keep":false,"reason":"A3: z","score":55}]}
                    """);

            FilterStage.Result result = stage.run(DOCUMENT, CONCEPTS, quizzes(3), prompts, MODEL, 1, 1);

            assertThat(result.verdicts()).extracting(FilterVerdict::quiz, FilterVerdict::keep, FilterVerdict::reason)
                    .containsExactly(tuple(1, false, "A5: x"), tuple(2, true, "보충(규칙 위반): Q3: y"),
                            tuple(3, false, "A3: z"));
        }

        @Test
        void 규칙_위반_문항이_근거_미매칭_문항보다_먼저_채워진다() {
            // 문항 1: 통과지만 근거 미매칭(점수 99), 문항 2: 규칙 위반(근거 일치, 점수 30) — 상한 1 → 2 가 채워진다
            respond("""
                    {"verdicts":[{"quiz":1,"keep":true,"reason":"a","score":99},
                                 {"quiz":2,"keep":false,"reason":"A5: b","score":30}]}
                    """);
            List<GeneratedQuiz> quizzes = List.of(quiz("질문 1", 1, false), quiz("질문 2", 1, true));

            FilterStage.Result result = stage.run(DOCUMENT, CONCEPTS, quizzes, prompts, MODEL, 1, 1);

            assertThat(result.verdicts()).extracting(FilterVerdict::quiz, FilterVerdict::keep, FilterVerdict::unmatched)
                    .containsExactly(tuple(1, false, true), tuple(2, true, false));
        }

        @Test
        void 근거_미매칭뿐이면_그것으로라도_채운다() {
            respond("""
                    {"verdicts":[{"quiz":1,"keep":true,"reason":"a","score":60},
                                 {"quiz":2,"keep":true,"reason":"b","score":90}]}
                    """);
            List<GeneratedQuiz> quizzes = List.of(quiz("질문 1", 1, false), quiz("질문 2", 1, false));

            FilterStage.Result result = stage.run(DOCUMENT, CONCEPTS, quizzes, prompts, MODEL, 1, 1);

            assertThat(result.verdicts()).extracting(FilterVerdict::quiz, FilterVerdict::keep, FilterVerdict::unmatched,
                            FilterVerdict::reason)
                    .containsExactly(tuple(1, false, true, "a"), tuple(2, true, true, "보충(근거 미매칭): b"));
        }

        @Test
        void 상한이_없으면_규칙_위반_문항은_채우지_않는다() {
            respond("""
                    {"verdicts":[{"quiz":1,"keep":false,"reason":"A5: x","score":90}]}
                    """);

            FilterStage.Result result = stage.run(DOCUMENT, CONCEPTS, quizzes(1), prompts, MODEL, 1, null);

            assertThat(result.verdicts()).extracting(FilterVerdict::keep).containsExactly(false);
        }

        @Test
        void 상한이_없으면_통과_문항을_전부_유지한다() {
            // given
            respond("""
                    {"verdicts":[{"quiz":1,"keep":true,"reason":"a","score":1},
                                 {"quiz":2,"keep":true,"reason":"b","score":2}]}
                    """);

            // when
            FilterStage.Result result = stage.run(DOCUMENT, CONCEPTS, quizzes(2), prompts, MODEL, 1, null);

            // then
            assertThat(result.verdicts()).extracting(FilterVerdict::keep).containsExactly(true, true);
            assertThat(result.verdicts()).extracting(FilterVerdict::score).containsExactly(1, 2);
        }
    }

    // DEV-652 — 근거를 청크 원문에서 못 찾은 문항은 개념당 상한을 적용하기 전에 후보에서 뺀다
    @Nested
    class 근거_미매칭 {

        @Test
        void 미매칭_1등은_상한_전에_빠지고_근거_맞는_2등이_채택된다() {
            // given — 같은 개념 문항 3개, 1등(95)만 근거 미매칭, 상한 1
            respond("""
                    {"verdicts":[{"quiz":1,"keep":true,"reason":"a","score":95},
                                 {"quiz":2,"keep":true,"reason":"b","score":80},
                                 {"quiz":3,"keep":true,"reason":"c","score":70}]}
                    """);
            List<GeneratedQuiz> quizzes = List.of(quiz("질문 1", 1, false), quiz("질문 2", 1, true), quiz("질문 3", 1, true));

            // when
            FilterStage.Result result = stage.run(DOCUMENT, CONCEPTS, quizzes, prompts, MODEL, 1, 1);

            // then — 1 은 미매칭(overflow 아님, 사유·점수 유지), 2 채택, 3 은 상한에 밀린 overflow
            assertThat(result.verdicts()).extracting(FilterVerdict::quiz, FilterVerdict::keep, FilterVerdict::unmatched,
                            FilterVerdict::overflow, FilterVerdict::reason, FilterVerdict::score)
                    .containsExactly(tuple(1, false, true, false, "a", 95), tuple(2, true, false, false, "b", 80),
                            tuple(3, false, false, true, "c", 70));
        }

        @Test
        void 동점이면_근거_매칭_뒤_생성_순서로_채택한다() {
            // given — 전부 90점, 1 은 미매칭
            respond("""
                    {"verdicts":[{"quiz":1,"keep":true,"reason":"a","score":90},
                                 {"quiz":2,"keep":true,"reason":"b","score":90},
                                 {"quiz":3,"keep":true,"reason":"c","score":90}]}
                    """);
            List<GeneratedQuiz> quizzes = List.of(quiz("질문 1", 1, false), quiz("질문 2", 1, true), quiz("질문 3", 1, true));

            // when
            FilterStage.Result result = stage.run(DOCUMENT, CONCEPTS, quizzes, prompts, MODEL, 1, 1);

            // then
            assertThat(result.verdicts()).extracting(FilterVerdict::quiz, FilterVerdict::keep, FilterVerdict::unmatched,
                            FilterVerdict::overflow)
                    .containsExactly(tuple(1, false, true, false), tuple(2, true, false, false),
                            tuple(3, false, false, true));
        }

        @Test
        void 전부_미매칭이면_점수_상위_문항을_보충으로_유지하고_overflow_는_없다() {
            // given
            respond("""
                    {"verdicts":[{"quiz":1,"keep":true,"reason":"a","score":95},
                                 {"quiz":2,"keep":true,"reason":"b","score":80}]}
                    """);
            List<GeneratedQuiz> quizzes = List.of(quiz("질문 1", 1, false), quiz("질문 2", 1, false));

            // when
            FilterStage.Result result = stage.run(DOCUMENT, CONCEPTS, quizzes, prompts, MODEL, 1, 1);

            // then — 개념이 비지 않게 점수 상위 1개를 보충(2026-10-27 결정, DEV-652 "포기" 정책 대체). 나머지는 미매칭 그대로
            assertThat(result.verdicts())
                    .extracting(FilterVerdict::keep, FilterVerdict::unmatched, FilterVerdict::overflow)
                    .containsExactly(tuple(true, true, false), tuple(false, true, false));
        }

        @Test
        void 상한이_없어도_미매칭은_제외한다() {
            // given
            respond("""
                    {"verdicts":[{"quiz":1,"keep":true,"reason":"a","score":95},
                                 {"quiz":2,"keep":true,"reason":"b","score":80}]}
                    """);
            List<GeneratedQuiz> quizzes = List.of(quiz("질문 1", 1, false), quiz("질문 2", 1, true));

            // when
            FilterStage.Result result = stage.run(DOCUMENT, CONCEPTS, quizzes, prompts, MODEL, 1, null);

            // then
            assertThat(result.verdicts()).extracting(FilterVerdict::keep, FilterVerdict::unmatched)
                    .containsExactly(tuple(false, true), tuple(true, false));
        }

        @Test
        void 판정_누락_문항도_미매칭이면_제외한다() {
            // given — 응답에 없어 fail-open 으로 keep 이 될 문항이지만 근거가 없다
            respond("""
                    {"verdicts":[]}
                    """);
            List<GeneratedQuiz> quizzes = List.of(quiz("질문 1", 1, false), quiz("질문 2", 1, true));

            // when
            FilterStage.Result result = stage.run(DOCUMENT, CONCEPTS, quizzes, prompts, MODEL, 1, 1);

            // then
            assertThat(result.verdicts())
                    .extracting(FilterVerdict::keep, FilterVerdict::unmatched, FilterVerdict::reason)
                    .containsExactly(tuple(false, true, "판정 누락"), tuple(true, false, "판정 누락"));
        }

        @Test
        void 필터_탈락_문항은_미매칭으로_표시하지_않는다() {
            // given — 모델이 이미 떨어뜨린 문항은 근거와 무관하게 필터 탈락이다
            respond("""
                    {"verdicts":[{"quiz":1,"keep":false,"reason":"A5","score":10},
                                 {"quiz":2,"keep":true,"reason":"b","score":80}]}
                    """);
            List<GeneratedQuiz> quizzes = List.of(quiz("질문 1", 1, false), quiz("질문 2", 1, true));

            // when
            FilterStage.Result result = stage.run(DOCUMENT, CONCEPTS, quizzes, prompts, MODEL, 1, 1);

            // then
            assertThat(result.verdicts())
                    .extracting(FilterVerdict::keep, FilterVerdict::unmatched, FilterVerdict::overflow)
                    .containsExactly(tuple(false, false, false), tuple(true, false, false));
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
