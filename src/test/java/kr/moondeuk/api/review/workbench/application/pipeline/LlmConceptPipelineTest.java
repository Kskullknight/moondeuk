package kr.moondeuk.api.review.workbench.application.pipeline;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.core.task.SyncTaskExecutor;

import kr.moondeuk.api.review.generation.infrastructure.ai.LlmClient;
import kr.moondeuk.api.review.generation.infrastructure.ai.LlmConcurrencyLimiter;
import kr.moondeuk.api.review.generation.infrastructure.ai.LlmSchemas;
import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.chunk.Chunk;
import kr.moondeuk.api.review.workbench.application.concept.ConceptJson.SegmentedConcept;
import kr.moondeuk.api.review.workbench.application.concept.ConceptJson.Segmentation;
import kr.moondeuk.api.review.workbench.application.concept.ConceptPromptProvider;
import kr.moondeuk.api.review.workbench.application.concept.ConceptQuizGenerator;
import kr.moondeuk.api.review.workbench.application.concept.ConceptQuizVerifier;
import kr.moondeuk.api.review.workbench.application.pipeline.LlmConceptPipeline.Planned;
import kr.moondeuk.api.review.generation.domain.sentence.ConceptPlan;
import kr.moondeuk.api.review.workbench.domain.PipelineResult;
import kr.moondeuk.api.support.ConceptPrompts;

// 갈래 3 LLM 개념 분할 — 번호 붙인 조각 전문 1회 호출 → 개념·근거 조각 → 조각 공유 개념끼리 한 호출로 생성
class LlmConceptPipelineTest {

    private static final String Q = "{\"conceptIndex\":%d,\"question\":\"%s\",\"answer\":\"%s\",\"choices\":[\"%s\",\"b\",\"c\",\"d\"]}";

    private final LlmClient llmClient = mock(LlmClient.class);
    private final ConceptPromptProvider prompts = ConceptPrompts.realProvider();
    private final LlmConcurrencyLimiter limiter = new LlmConcurrencyLimiter(4);
    private final ConceptQuizVerifier verifier = new ConceptQuizVerifier(llmClient, prompts, new SyncTaskExecutor(), limiter);
    private final LlmConceptPipeline pipeline = new LlmConceptPipeline(llmClient, prompts, limiter,
            new ConceptQuizGenerator(llmClient, prompts, new SyncTaskExecutor(), limiter, 100_000), verifier, 200_000);

    // 조각: [1] 프로세스 [2] PCB (청크 0) / [3] 스레드 (청크 1)
    private static final List<Chunk> CHUNKS = List.of(
            Chunk.of("프로세스는 실행 중인 프로그램이다.\n\nPCB 는 프로세스 정보를 담는 자료구조다."),
            Chunk.of("스레드는 프로세스 안의 실행 흐름이다."));

    private static PipelineContext context(Map<String, Object> options) {
        return new PipelineContext(() -> List.of(), "sum", "gen", 30, options);
    }

    @Test
    void 분할_응답으로_개념_계획을_만들고_조각을_공유하는_개념은_한_호출로_생성하며_결과에_개념_번호가_붙는다() {
        when(llmClient.completeStructured(eq("gen"), anyString(), argThat(p -> p != null && p.contains("[1] 프로세스는")),
                eq("concept_segmentation"), eq(LlmSchemas.CONCEPT_SEGMENTATION_SCHEMA), anyInt()))
                .thenReturn("""
                        {"learningGoal":"운영체제 프로세스","concepts":[
                          {"name":"프로세스","definition":"실행 중인 프로그램","fragments":[1,2]},
                          {"name":"PCB","definition":"제어 블록","fragments":[2,9]},
                          {"name":"스레드","definition":"실행 흐름","fragments":[3]},
                          {"name":"허깅","definition":"근거 없음","fragments":[]}]}
                        """);
        // 그룹 1 = 프로세스·PCB(조각 2 공유), 그룹 2 = 스레드
        when(llmClient.completeStructured(eq("gen"), anyString(), argThat(p -> p != null && p.contains("[1] 프로세스:") && p.contains("[2] PCB:")),
                eq("quizzes_with_concept"), anyString(), anyInt()))
                .thenReturn("{\"quizzes\":[" + Q.formatted(1, "q1", "a1", "a1") + "," + Q.formatted(2, "q2", "a2", "a2") + "]}");
        when(llmClient.completeStructured(eq("gen"), anyString(), argThat(p -> p != null && p.contains("[3] 스레드:")),
                eq("quizzes_with_concept"), anyString(), anyInt()))
                .thenReturn("{\"quizzes\":[" + Q.formatted(3, "q3", "a3", "a3") + "]}");

        PipelineResult result = pipeline.run(CHUNKS, context(Map.of("minFragmentChars", 1, "quizzesPerConcept", 1)));

        assertThat(result.quizzes()).extracting(PipelineResult.GeneratedQuiz::conceptIndex).containsExactly(1, 2, 3);
        assertThat(result.quizzes().get(0).provenance().chunks()).containsExactly(0);
        assertThat(result.quizzes().get(2).provenance().chunks()).containsExactly(1);
        assertThat(result.groups()).hasSize(2);
        assertThat(result.groups().get(0).chunks()).containsExactly(0);
        // 기본 옵션은 과생성 2배·판정 켬 — 생성 호출마다 판정 호출이 따르고, 판정 응답이 없으면(mock null) 아무도 안 지운다
        assertThat(result.steps()).extracting(s -> s.kind()).containsExactly("segment", "generate", "generate", "verify", "verify");
        assertThat(result.quizzes()).hasSize(3);
        @SuppressWarnings("unchecked")
        Map<String, Object> verify = (Map<String, Object>) result.meta().get("verify");
        assertThat(verify).containsEntry("enabled", true).containsEntry("kept", 3);
        assertThat((List<?>) result.meta().get("removedQuizzes")).isEmpty();
        assertThat(result.meta().get("conceptCount")).isEqualTo(3);
        assertThat(result.meta().get("rawConceptCount")).isEqualTo(4);
        assertThat(result.meta().get("invalidFragmentRefs")).isEqualTo(List.of(9));
        assertThat((List<?>) result.meta().get("ungroundedConcepts")).hasSize(1);
        assertThat(result.meta().get("learningGoal")).isEqualTo("운영체제 프로세스");
        assertThat(result.meta().get("coverage")).isEqualTo(Map.of("withQuiz", List.of(1, 2, 3), "without", List.of()));
    }

    @Test
    void groupShared_가_꺼지면_개념마다_한_호출() {
        Segmentation segmentation = new Segmentation("", List.of(
                new SegmentedConcept("A", "a", List.of(1, 2)), new SegmentedConcept("B", "b", List.of(2, 3))));

        Planned shared = LlmConceptPipeline.plan(segmentation, 3, true);
        Planned separate = LlmConceptPipeline.plan(segmentation, 3, false);

        assertThat(shared.plan().groups()).hasSize(1);
        assertThat(shared.plan().group(1).fragments()).containsExactly(0, 1, 2);
        assertThat(separate.plan().groups()).hasSize(2);
        assertThat(separate.plan().concept(2).group()).isEqualTo(2);
    }

    @Test
    void 그룹_순서는_가장_앞_조각_순이고_개념_번호는_응답_순이다() {
        Segmentation segmentation = new Segmentation("", List.of(
                new SegmentedConcept("뒤", "", List.of(5)), new SegmentedConcept("앞", "", List.of(1))));

        ConceptPlan plan = LlmConceptPipeline.plan(segmentation, 6, true).plan();

        assertThat(plan.concept(1).name()).isEqualTo("뒤");
        assertThat(plan.concept(1).group()).isEqualTo(2);
        assertThat(plan.group(1).concepts()).containsExactly(2);
    }

    @Test
    void 입력이_토큰_마진을_넘으면_호출_전에_실패한다() {
        LlmConceptPipeline tiny = new LlmConceptPipeline(llmClient, prompts, limiter,
                new ConceptQuizGenerator(llmClient, prompts, new SyncTaskExecutor(), limiter, 100_000), verifier, 10);

        assertThatThrownBy(() -> tiny.run(CHUNKS, context(Map.of())))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("토큰 마진");
    }
}
