package kr.moondeuk.api.review.workbench.application.pipeline;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import kr.moondeuk.api.review.generation.application.StackedQuizGenerationService;
import kr.moondeuk.api.review.generation.application.dto.LlmCallRecord;
import kr.moondeuk.api.review.generation.application.dto.StackedGenerationResult;
import org.mockito.ArgumentCaptor;
import kr.moondeuk.api.support.StackedSummaryPrompts;
import kr.moondeuk.api.review.generation.application.dto.StackedOverrides;
import kr.moondeuk.api.review.generation.application.dto.StackedGenerationResult.BoundaryDecision;
import kr.moondeuk.api.review.generation.application.dto.StackedGenerationResult.SegmentPlan;
import kr.moondeuk.api.review.generation.infrastructure.ai.LlmClient;
import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.chunk.Chunk;
import kr.moondeuk.api.review.quiz.domain.QuizCommand;
import kr.moondeuk.api.review.workbench.domain.PipelineResult;
import kr.moondeuk.api.review.workbench.domain.Provenance;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

class PipelinesTest {

    private static final List<Chunk> CHUNKS = List.of(Chunk.of("청크0"), Chunk.of("청크1"), Chunk.of("청크2"));
    private static final PipelineContext CONTEXT = new PipelineContext(
            () -> List.of(new float[]{1f}, new float[]{1f}, new float[]{1f}), "model", null, 25, Map.of());
    private static final PipelineContext WITH_GEN_MODEL = new PipelineContext(
            () -> List.of(new float[]{1f}, new float[]{1f}, new float[]{1f}), "model", "gen-model", 25, Map.of());

    private static QuizCommand quiz(String question) {
        return new QuizCommand(question, "정답", List.of("정답", "오답1", "오답2", "오답3"));
    }

    private static BaselinePipeline baseline(LlmClient llmClient) {
        return new BaselinePipeline(llmClient, StackedSummaryPrompts.realProvider());
    }

    @Nested
    class Baseline {

        @Test
        void 문서를_통째로_한_번에_생성하고_출처는_없다() {
            // given
            LlmClient llmClient = mock(LlmClient.class);
            when(llmClient.generateQuizCommandsFromMarkdown(eq("청크0\n\n청크1\n\n청크2"), anyString()))
                    .thenReturn(List.of(quiz("q1"), quiz("q2")));

            // when
            PipelineResult result = baseline(llmClient).run(CHUNKS, CONTEXT);

            // then
            assertThat(baseline(llmClient).id()).isEqualTo("baseline");
            assertThat(result.meta()).containsEntry("budget", 25);
            assertThat(result.quizzes()).extracting(PipelineResult.GeneratedQuiz::question).containsExactly("q1", "q2");
            assertThat(result.quizzes()).allSatisfy(q -> assertThat(q.provenance()).isNull());
            assertThat(result.groups()).hasSize(1);
            assertThat(result.groups().get(0).chunkEnd()).isEqualTo(3);
            assertThat(result.steps()).extracting(LlmCallRecord::kind).containsExactly("generate");
        }

        @Test
        void 예산을_문항_수_지시문으로_항상_덧붙이고_지정_모델로_생성한다() {
            // given
            LlmClient llmClient = mock(LlmClient.class);
            when(llmClient.generateQuizCommandsFromMarkdown(eq("gen-model"), eq("청크0\n\n청크1\n\n청크2"), anyString()))
                    .thenReturn(List.of(quiz("q1")));

            // when
            PipelineResult result = baseline(llmClient).run(CHUNKS, WITH_GEN_MODEL);

            // then
            ArgumentCaptor<String> instruction = ArgumentCaptor.forClass(String.class);
            verify(llmClient).generateQuizCommandsFromMarkdown(eq("gen-model"), anyString(), instruction.capture());
            assertThat(instruction.getValue()).contains("25문제");
            assertThat(result.quizzes()).hasSize(1);
            assertThat(result.steps().get(0).modelId()).isEqualTo("gen-model");
            assertThat(result.meta()).containsEntry("budget", 25);
            verify(llmClient, never()).generateQuizCommandsFromMarkdown(anyString());
        }
    }

    @Nested
    class Refine {

        @Test
        void 기존_적층_서비스에_위임하고_세그먼트_생성_수로_출처를_복원한다() {
            // given — 세그먼트1 [0,2) 2문항, 세그먼트2 [2,3) 1문항
            StackedQuizGenerationService stacked = mock(StackedQuizGenerationService.class);
            List<BoundaryDecision> boundaries = List.of(new BoundaryDecision(1, 0.9, null, null, false));
            when(stacked.generateFromChunks(CHUNKS, "model", null, new StackedOverrides(25, null, null)))
                    .thenReturn(new StackedGenerationResult(3, 2,
                    List.of(quiz("q1"), quiz("q2"), quiz("q3")),
                    List.of(new StackedGenerationResult.SummaryStep(1, 1, "model", 10, 5, 3L, "요약")),
                    boundaries,
                    List.of(new SegmentPlan(1, 0, 2, 6, "핵심", 2, 2), new SegmentPlan(2, 2, 3, 3, "보조", 1, 1)),
                    List.of(new LlmCallRecord("allocate", null, null, 1, 1, 1L))));

            // when
            PipelineResult result = new RefinePipeline(stacked).run(CHUNKS, CONTEXT);

            // then
            assertThat(result.quizzes()).extracting(PipelineResult.GeneratedQuiz::provenance)
                    .containsExactly(new Provenance(0, 2), new Provenance(0, 2), new Provenance(2, 3));
            assertThat(result.groups()).extracting(PipelineResult.Group::quizCount).containsExactly(2, 1);
            assertThat(result.groups()).extracting(PipelineResult.Group::weight).containsExactly(6, 3);
            assertThat(result.steps()).extracting(LlmCallRecord::kind).containsExactly("summary", "allocate");
            assertThat(result.steps().get(0).modelId()).isEqualTo("model");
            assertThat(result.meta()).containsEntry("boundaries", boundaries)
                    .containsEntry("budgetSource", "request")
                    .containsEntry("boundaryAlpha", "default");
        }

        @Test
        void 경계_옵션은_오버라이드로_서비스에_전달된다() {
            StackedQuizGenerationService stacked = mock(StackedQuizGenerationService.class);
            PipelineContext ctx = new PipelineContext(CONTEXT.chunkEmbeddings(), "model", null, 10,
                    Map.of("boundaryAlpha", 0.6, "minSegmentChunks", "3"));
            when(stacked.generateFromChunks(CHUNKS, "model", null, new StackedOverrides(10, 0.6, 3)))
                    .thenReturn(new StackedGenerationResult(3, 1, List.of(quiz("q1")), List.of(), List.of(),
                            List.of(new SegmentPlan(1, 0, 3, 5, "r", 1, 1)), List.of()));

            PipelineResult result = new RefinePipeline(stacked).run(CHUNKS, ctx);

            assertThat(result.quizzes()).hasSize(1);
            assertThat(result.meta()).containsEntry("boundaryAlpha", 0.6).containsEntry("minSegmentChunks", 3);
        }

        @Test
        void 청크가_하나면_통째_생성이라_출처는_전체_범위다() {
            // given
            StackedQuizGenerationService stacked = mock(StackedQuizGenerationService.class);
            List<Chunk> single = List.of(Chunk.of("청크0"));
            when(stacked.generateFromChunks(single, "model", null, new StackedOverrides(25, null, null)))
                    .thenReturn(new StackedGenerationResult(1, 1,
                    List.of(quiz("q1")), List.of(), List.of(), List.of(), List.of()));

            // when
            PipelineResult result = new RefinePipeline(stacked).run(single, CONTEXT);

            // then
            assertThat(result.quizzes().get(0).provenance()).isEqualTo(new Provenance(0, 1));
            assertThat(result.groups()).hasSize(1);
        }
    }

    @Nested
    class 컨텍스트 {

        @Test
        void 정수_옵션은_없으면_기본값이고_숫자면_변환한다() {
            // given
            PipelineContext ctx = new PipelineContext(() -> List.of(), "m", null, 1, Map.of("targetChars", 5000));

            // when & then
            assertThat(ctx.intOption("targetChars", 1)).isEqualTo(5000);
            assertThat(ctx.intOption("없음", 7)).isEqualTo(7);
        }

        @Test
        void 실수_불리언_문자열_옵션은_문자열_입력도_변환하고_없으면_null이나_기본값이다() {
            PipelineContext ctx = new PipelineContext(() -> List.of(), "m", null, 1, Map.of(
                    "alpha", "0.6", "flag", "false", "rep", " medoid ", "n", 3));

            assertThat(ctx.doubleOptionOrNull("alpha")).isEqualTo(0.6);
            assertThat(ctx.doubleOptionOrNull("없음")).isNull();
            assertThat(ctx.intOptionOrNull("n")).isEqualTo(3);
            assertThat(ctx.intOptionOrNull("없음")).isNull();
            assertThat(ctx.boolOption("flag", true)).isFalse();
            assertThat(ctx.boolOption("없음", true)).isTrue();
            assertThat(ctx.stringOption("rep", "full")).isEqualTo("medoid");
            assertThat(ctx.stringOption("없음", "full")).isEqualTo("full");
        }
    }
}
