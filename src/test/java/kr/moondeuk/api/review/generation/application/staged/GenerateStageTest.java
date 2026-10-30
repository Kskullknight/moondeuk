package kr.moondeuk.api.review.generation.application.staged;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayDeque;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import kr.moondeuk.api.review.generation.exception.QuizJsonParseException;
import kr.moondeuk.api.review.generation.infrastructure.ai.LlmConcurrencyLimiter;
import kr.moondeuk.api.review.generation.domain.staged.ChunkOutcome.Concept;
import kr.moondeuk.api.review.generation.domain.staged.ChunkOutcome.GeneratedQuiz;
import kr.moondeuk.api.support.FakeLlmClient;
import kr.moondeuk.api.support.StagedPromptsSupport;

// 청크 원문 + 개념 → 개념당 N문항 구조화 생성. 정제는 운영과 같다(거절·빈 값·보기 4개·정답 1개). 범위 밖 conceptIndex 는
// null 로 두되 문항은 버리지 않는다(연결 오류도 관측 대상).
class GenerateStageTest {

    private static final String MODEL = "test.generation-model";
    private static final String DOCUMENT = "TCP 는 연결형 프로토콜이다. UDP 는 비연결형이다.";
    private static final List<Concept> CONCEPTS = List.of(new Concept(1, "TCP", "연결형"), new Concept(2, "UDP", "비연결형"));

    private FakeLlmClient llmClient;
    private GenerateStage stage;
    private StagedPrompts prompts;

    @BeforeEach
    void setUp() {
        llmClient = new FakeLlmClient();
        stage = new GenerateStage(llmClient, new LlmConcurrencyLimiter(8));
        prompts = StagedPromptsSupport.realDefaults().defaults();
    }

    private void respond(String json) {
        llmClient.structuredResponses.put("quizzes_with_evidence", new ArrayDeque<>(List.of(json)));
    }

    @Nested
    class 정제 {

        @Test
        void 정제를_통과한_문항만_돌려주고_나머지는_dropped_로_센다() {
            // given — 정상 4지 / 보기 3개 / 정답이 보기에 없음
            respond("""
                    {"quizzes":[
                      {"conceptIndex":1,"question":"TCP 의 특징은?","answer":"연결형","choices":["연결형","비연결형","무상태","브로드캐스트"],"negative":false},
                      {"conceptIndex":2,"question":"UDP 는?","answer":"비연결형","choices":["비연결형","연결형","무상태"],"negative":false},
                      {"conceptIndex":2,"question":"UDP 의 특징은?","answer":"비연결형","choices":["연결형","무상태","브로드캐스트","신뢰성"],"negative":true}
                    ]}
                    """);

            // when
            GenerateStage.Result result = stage.run(DOCUMENT, CONCEPTS, prompts, MODEL, 2, 1);

            // then
            assertThat(result.quizzes()).hasSize(1);
            assertThat(result.quizzes().get(0).question()).isEqualTo("TCP 의 특징은?");
            assertThat(result.quizzes().get(0).conceptIndex()).isEqualTo(1);
            assertThat(result.quizzes().get(0).negative()).isFalse();
            assertThat(result.dropped()).isEqualTo(2);
            assertThat(result.call().kind()).isEqualTo("generate");
            assertThat(result.call().segment()).isEqualTo(1);
            assertThat(result.call().modelId()).isEqualTo(MODEL);
        }

        @Test
        void 범위_밖_conceptIndex_는_null_로_두되_문항은_유지한다() {
            // given — 개념 2개인데 conceptIndex 9
            respond("""
                    {"quizzes":[
                      {"conceptIndex":9,"question":"TCP 의 특징은?","answer":"연결형","choices":["연결형","비연결형","무상태","브로드캐스트"],"negative":false}
                    ]}
                    """);

            // when
            GenerateStage.Result result = stage.run(DOCUMENT, CONCEPTS, prompts, MODEL, 2, 1);

            // then
            assertThat(result.quizzes()).extracting(GeneratedQuiz::conceptIndex).containsExactly((Integer) null);
            assertThat(result.dropped()).isZero();
        }

        @Test
        void 응답이_깨지면_QuizJsonParseException() {
            // given
            respond("{");

            // when & then
            assertThatThrownBy(() -> stage.run(DOCUMENT, CONCEPTS, prompts, MODEL, 2, 1))
                    .isInstanceOf(QuizJsonParseException.class);
        }
    }

    @Nested
    class 프롬프트와_상한 {

        @Test
        void 프롬프트에_원문_개념_줄_개념당_문항_수가_치환된다() {
            // given
            respond("""
                    {"quizzes":[]}
                    """);

            // when
            stage.run(DOCUMENT, CONCEPTS, prompts, MODEL, 2, 1);

            // then
            assertThat(llmClient.structuredPrompts).hasSize(1);
            assertThat(llmClient.structuredPrompts.get(0)).startsWith("quizzes_with_evidence\n").contains(DOCUMENT)
                    .contains("[1] TCP: 연결형").contains("[2] UDP: 비연결형").contains("정확히 2개")
                    .doesNotContain("{document}").doesNotContain("{concepts}").doesNotContain("{perConcept}");
        }

        @Test
        void 출력_토큰_상한은_개념수와_문항수에_비례한다() {
            // given & when & then — 1024 + 500·perConcept·개념수(근거 원문 포함), 상한 16384
            assertThat(GenerateStage.outputTokens(3, 2)).isEqualTo(4024);
            assertThat(GenerateStage.outputTokens(100, 100)).isEqualTo(16384);
        }
    }
}
