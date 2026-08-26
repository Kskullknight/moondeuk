package kr.moondeuk.api.review.workbench.application.pipeline;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import kr.moondeuk.api.review.generation.application.SegmentQuizGenerator;
import kr.moondeuk.api.review.generation.application.StackedQuizGenerationService;
import kr.moondeuk.api.review.generation.application.dto.LlmCallRecord;
import kr.moondeuk.api.review.generation.application.dto.SegmentGeneration;
import kr.moondeuk.api.review.generation.application.dto.SegmentGeneration.SegmentQuizzes;
import kr.moondeuk.api.review.generation.application.dto.SegmentSpec;
import kr.moondeuk.api.review.generation.application.dto.StackedGenerationResult;
import kr.moondeuk.api.review.generation.application.dto.StackedGenerationResult.BoundaryDecision;
import kr.moondeuk.api.review.generation.application.dto.StackedGenerationResult.SegmentPlan;
import kr.moondeuk.api.review.generation.infrastructure.ai.LlmClient;
import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.chunk.Chunk;
import kr.moondeuk.api.review.quiz.domain.QuizCommand;
import kr.moondeuk.api.review.workbench.application.SegmentSummarizer;
import kr.moondeuk.api.review.workbench.application.SegmentSummarizer.SummaryBatch;
import kr.moondeuk.api.review.workbench.domain.PipelineResult;
import kr.moondeuk.api.review.workbench.domain.Provenance;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;
import java.util.Map;

class PipelinesTest {

    private static final List<Chunk> CHUNKS = List.of(Chunk.of("청크0"), Chunk.of("청크1"), Chunk.of("청크2"));
    private static final PipelineContext CONTEXT = new PipelineContext(
            () -> List.of(new float[]{1f}, new float[]{1f}, new float[]{1f}), "model", 25, Map.of());

    private static QuizCommand quiz(String question) {
        return new QuizCommand(question, "정답", List.of("정답", "오답1", "오답2", "오답3"));
    }

    @Nested
    class V4 {

        @Test
        void 문서를_통째로_한_번에_생성하고_출처는_없다() {
            // given
            LlmClient llmClient = mock(LlmClient.class);
            when(llmClient.generateQuizCommandsFromMarkdown("청크0\n\n청크1\n\n청크2"))
                    .thenReturn(List.of(quiz("q1"), quiz("q2")));

            // when
            PipelineResult result = new V4Pipeline(llmClient).run(CHUNKS, CONTEXT);

            // then
            assertThat(new V4Pipeline(llmClient).id()).isEqualTo("v4");
            assertThat(result.quizzes()).extracting(PipelineResult.GeneratedQuiz::question).containsExactly("q1", "q2");
            assertThat(result.quizzes()).allSatisfy(q -> assertThat(q.provenance()).isNull());
            assertThat(result.groups()).hasSize(1);
            assertThat(result.groups().get(0).chunkEnd()).isEqualTo(3);
            assertThat(result.steps()).extracting(LlmCallRecord::kind).containsExactly("generate");
        }
    }

    @Nested
    class Structural {

        @Test
        void 청크_하나가_세그먼트_하나이고_요약_후_공통_꼬리로_생성한다() {
            // given
            SegmentSummarizer summarizer = mock(SegmentSummarizer.class);
            SegmentQuizGenerator generator = mock(SegmentQuizGenerator.class);
            when(summarizer.summarizeAll(eq(CHUNKS), anyList(), eq("model")))
                    .thenReturn(new SummaryBatch(List.of("s0", "s1", "s2"),
                            List.of(new LlmCallRecord("summary", 1, "model", 1, 1, 1L))));
            when(generator.generate(eq(CHUNKS), anyList(), eq(25))).thenReturn(new SegmentGeneration(
                    List.of(new SegmentQuizzes(1, 0, 1, List.of("k"), List.of(quiz("q1"))),
                            new SegmentQuizzes(2, 1, 2, List.of(), List.of()),
                            new SegmentQuizzes(3, 2, 3, List.of("k"), List.of(quiz("q3")))),
                    List.of(new LlmCallRecord("allocate", null, null, 1, 1, 1L))));

            // when
            PipelineResult result = new StructuralPipeline(summarizer, generator).run(CHUNKS, CONTEXT);

            // then
            ArgumentCaptor<List<SegmentSpec>> specs = ArgumentCaptor.forClass(List.class);
            verify(generator).generate(eq(CHUNKS), specs.capture(), eq(25));
            assertThat(specs.getValue()).extracting(SegmentSpec::allocationInput).containsExactly("s0", "s1", "s2");
            assertThat(specs.getValue()).extracting(SegmentSpec::chunkStart).containsExactly(0, 1, 2);
            assertThat(result.quizzes()).extracting(PipelineResult.GeneratedQuiz::provenance)
                    .containsExactly(new Provenance(0, 1), new Provenance(2, 3));
            assertThat(result.groups()).hasSize(3);
            assertThat(result.steps()).extracting(LlmCallRecord::kind).containsExactly("summary", "allocate");
            assertThat(result.meta()).containsEntry("segmentCount", 3);
        }
    }

    @Nested
    class Refine {

        @Test
        void 기존_적층_서비스에_위임하고_세그먼트_생성_수로_출처를_복원한다() {
            // given — 세그먼트1 [0,2) 2문항, 세그먼트2 [2,3) 1문항
            StackedQuizGenerationService stacked = mock(StackedQuizGenerationService.class);
            List<BoundaryDecision> boundaries = List.of(new BoundaryDecision(1, 0.9, null, null, false));
            when(stacked.generateFromChunks(CHUNKS, "model")).thenReturn(new StackedGenerationResult(3, 2,
                    List.of(quiz("q1"), quiz("q2"), quiz("q3")),
                    List.of(new StackedGenerationResult.SummaryStep(1, 1, "model", 10, 5, 3L, "요약")),
                    boundaries,
                    List.of(new SegmentPlan(1, 0, 2, List.of("a", "b"), 2), new SegmentPlan(2, 2, 3, List.of("c"), 1)),
                    List.of(new LlmCallRecord("allocate", null, null, 1, 1, 1L))));

            // when
            PipelineResult result = new RefinePipeline(stacked).run(CHUNKS, CONTEXT);

            // then
            assertThat(result.quizzes()).extracting(PipelineResult.GeneratedQuiz::provenance)
                    .containsExactly(new Provenance(0, 2), new Provenance(0, 2), new Provenance(2, 3));
            assertThat(result.groups()).extracting(PipelineResult.Group::quizCount).containsExactly(2, 1);
            assertThat(result.steps()).extracting(LlmCallRecord::kind).containsExactly("summary", "allocate");
            assertThat(result.steps().get(0).modelId()).isEqualTo("model");
            assertThat(result.meta()).containsEntry("boundaries", boundaries);
        }

        @Test
        void 청크가_하나면_통째_생성이라_출처는_전체_범위다() {
            // given
            StackedQuizGenerationService stacked = mock(StackedQuizGenerationService.class);
            List<Chunk> single = List.of(Chunk.of("청크0"));
            when(stacked.generateFromChunks(single, "model")).thenReturn(new StackedGenerationResult(1, 1,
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
            PipelineContext ctx = new PipelineContext(() -> List.of(), "m", 1, Map.of("targetChars", 5000));

            // when & then
            assertThat(ctx.intOption("targetChars", 1)).isEqualTo(5000);
            assertThat(ctx.intOption("없음", 7)).isEqualTo(7);
        }
    }
}
