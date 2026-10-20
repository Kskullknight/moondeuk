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
import kr.moondeuk.api.review.generation.infrastructure.ai.LlmSchemas;
import kr.moondeuk.api.review.generation.domain.staged.ChunkOutcome.Concept;
import kr.moondeuk.api.support.FakeLlmClient;
import kr.moondeuk.api.support.StagedPromptsSupport;

// 청크별 개념 추출 — CONCEPT_SCHEMA 구조화 호출 응답의 "이름: 정의" 문자열을 나눠 번호를 붙이고 상한까지 절삭한다.
class ConceptStageTest {

    private static final String MODEL = "test.generation-model";
    private static final String DOCUMENT = "TCP 는 연결형 프로토콜이다. UDP 는 비연결형이다.";

    private FakeLlmClient llmClient;
    private ConceptStage stage;
    private StagedPrompts prompts;

    @BeforeEach
    void setUp() {
        llmClient = new FakeLlmClient();
        stage = new ConceptStage(llmClient, new LlmConcurrencyLimiter(8));
        prompts = StagedPromptsSupport.realDefaults().defaults();
    }

    @Nested
    class 시스템_프롬프트 {

        @Test
        void 요청의_개념_시스템_프롬프트를_그대로_보낸다() {
            // given — 시스템 프롬프트만 바꾼 요청
            respond("""
                    {"learningGoal":"G","concepts":["TCP: 연결형"]}
                    """);
            StagedPrompts custom = new StagedPrompts(prompts.transcribeSystem(), prompts.transcribeUser(), "SYS-C",
                    prompts.conceptUser(), prompts.generateSystem(), prompts.generateUser(), prompts.filterSystem(),
                    prompts.filterUser());

            // when
            stage.run(DOCUMENT, custom, MODEL, 3, 1);

            // then
            assertThat(llmClient.structuredSystemPrompts).containsExactly("SYS-C");
        }
    }

    private void respond(String json) {
        llmClient.structuredResponses.put("concepts", new ArrayDeque<>(List.of(json)));
    }

    @Nested
    class 제목 {

        @Test
        void 청크_제목을_함께_받는다() {
            // given
            respond("""
                    {"title":" TCP 와 UDP ","learningGoal":"G","concepts":["TCP: 연결형"]}
                    """);

            // when
            ConceptStage.Result result = stage.run(DOCUMENT, prompts, MODEL, 3, 1);

            // then — 앞뒤 공백은 떼고 저장한다
            assertThat(result.title()).isEqualTo("TCP 와 UDP");
        }

        @Test
        void 제목은_topic_컬럼_길이_100자로_자른다() {
            // given
            respond("{\"title\":\"" + "가".repeat(150) + "\",\"learningGoal\":\"G\",\"concepts\":[]}");

            // when
            ConceptStage.Result result = stage.run(DOCUMENT, prompts, MODEL, 3, 1);

            // then
            assertThat(result.title()).hasSize(100);
        }

        @Test
        void 제목이_없으면_빈_문자열() {
            // given — 제목 폴백은 저장 단계(StagedGeneration)가 정한다
            respond("""
                    {"learningGoal":"G","concepts":["TCP: 연결형"]}
                    """);

            // when
            ConceptStage.Result result = stage.run(DOCUMENT, prompts, MODEL, 3, 1);

            // then
            assertThat(result.title()).isEmpty();
        }

        @Test
        void 운영_클러스터_스키마가_아니라_제목이_있는_전용_스키마로_호출한다() {
            // given
            respond("""
                    {"title":"T","learningGoal":"G","concepts":[]}
                    """);

            // when
            stage.run(DOCUMENT, prompts, MODEL, 3, 1);

            // then
            assertThat(llmClient.structuredSchemas).containsExactly(LlmSchemas.STAGED_CONCEPT_SCHEMA);
            assertThat(LlmSchemas.STAGED_CONCEPT_SCHEMA).contains("\"title\"");
            assertThat(LlmSchemas.CONCEPT_SCHEMA).doesNotContain("\"title\"");
        }

        @Test
        void 기본_시스템_프롬프트가_제목을_요구한다() {
            assertThat(prompts.conceptSystem()).contains("title");
        }
    }

    @Nested
    class 파싱 {

        @Test
        void 개념_문자열을_이름_정의로_나누고_번호를_붙인다() {
            // given
            respond("""
                    {"learningGoal":"G","concepts":["TCP: 연결형","UDP: 비연결형"]}
                    """);

            // when
            ConceptStage.Result result = stage.run(DOCUMENT, prompts, MODEL, 3, 1);

            // then
            assertThat(result.learningGoal()).isEqualTo("G");
            assertThat(result.concepts()).extracting(Concept::index, Concept::name, Concept::definition)
                    .containsExactly(tuple(1, "TCP", "연결형"), tuple(2, "UDP", "비연결형"));
            assertThat(result.call().kind()).isEqualTo("concept");
            assertThat(result.call().segment()).isEqualTo(1);
            assertThat(result.call().modelId()).isEqualTo(MODEL);
        }

        @Test
        void 상한을_넘는_개념은_절삭하고_이름_없는_항목은_버린다() {
            // given — 4개 중 ": 정의만" 1개, 상한 2
            respond("""
                    {"learningGoal":"G","concepts":["A: a",": 정의만","B: b","C: c"]}
                    """);

            // when
            ConceptStage.Result result = stage.run(DOCUMENT, prompts, MODEL, 2, 1);

            // then
            assertThat(result.concepts()).extracting(Concept::index, Concept::name)
                    .containsExactly(tuple(1, "A"), tuple(2, "B"));
        }

        @Test
        void 응답이_깨지면_QuizJsonParseException() {
            // given
            respond("{");

            // when & then
            assertThatThrownBy(() -> stage.run(DOCUMENT, prompts, MODEL, 3, 1))
                    .isInstanceOf(QuizJsonParseException.class);
        }

        @Test
        void 응답에_개념_배열이_없으면_빈_목록() {
            // given — FakeLlmClient 가 등록 응답이 없을 때 돌려주는 "{}"
            // when
            ConceptStage.Result result = stage.run(DOCUMENT, prompts, MODEL, 3, 1);

            // then
            assertThat(result.concepts()).isEmpty();
            assertThat(result.learningGoal()).isEmpty();
        }
    }

    @Nested
    class 프롬프트 {

        @Test
        void 프롬프트에_원문과_상한이_치환된다() {
            // given
            respond("""
                    {"learningGoal":"G","concepts":[]}
                    """);

            // when
            stage.run(DOCUMENT, prompts, MODEL, 2, 1);

            // then — 스키마 이름 concepts, 원문·"최대 2개"
            assertThat(llmClient.structuredPrompts).hasSize(1);
            assertThat(llmClient.structuredPrompts.get(0)).startsWith("concepts\n").contains(DOCUMENT)
                    .contains("최대 2개").doesNotContain("{document}").doesNotContain("{max}");
        }
    }
}
