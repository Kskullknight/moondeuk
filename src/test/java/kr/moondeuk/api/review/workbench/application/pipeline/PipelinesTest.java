package kr.moondeuk.api.review.workbench.application.pipeline;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import kr.moondeuk.api.review.generation.application.dto.LlmCallRecord;
import org.mockito.ArgumentCaptor;
import kr.moondeuk.api.support.StackedSummaryPrompts;
import kr.moondeuk.api.review.generation.infrastructure.ai.LlmClient;
import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.chunk.Chunk;
import kr.moondeuk.api.review.quiz.domain.QuizCommand;
import kr.moondeuk.api.review.workbench.domain.PipelineResult;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

class PipelinesTest {

    private static final List<Chunk> CHUNKS = List.of(Chunk.of("청크0"), Chunk.of("청크1"), Chunk.of("청크2"));
    private static final PipelineContext CONTEXT = new PipelineContext(
            () -> List.of(new float[]{1f}, new float[]{1f}, new float[]{1f}), "model", "ctx-gen", 25, Map.of());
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
            when(llmClient.generateQuizCommandsFromMarkdown(eq("ctx-gen"), eq("청크0\n\n청크1\n\n청크2"), anyString()))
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
        }

        @Test
        void 슬롯_옵션의_생성_모델이_실행_기본_모델을_덮어쓴다() {
            // given — 실행 모델 gen-model, 슬롯 옵션 slot-model
            LlmClient llmClient = mock(LlmClient.class);
            when(llmClient.generateQuizCommandsFromMarkdown(eq("slot-model"), anyString(), anyString()))
                    .thenReturn(List.of(quiz("q1")));
            PipelineContext ctx = new PipelineContext(() -> List.of(), "model", "gen-model", 25,
                    Map.of("generationModelId", "slot-model"));

            // when
            PipelineResult result = baseline(llmClient).run(CHUNKS, ctx);

            // then
            assertThat(result.steps().get(0).modelId()).isEqualTo("slot-model");
            verify(llmClient, never()).generateQuizCommandsFromMarkdown(eq("gen-model"), anyString(), anyString());
        }
    }

    @Nested
    class 컨텍스트 {

        @Test
        void 역할별_모델은_슬롯_옵션_실행_기본_생성_모델_순으로_후퇴한다() {
            // 옵션 없음 → 실행 단위 값, importance·concept 은 생성 모델
            PipelineContext plain = new PipelineContext(() -> List.of(), "sum", "gen", 1, Map.of());
            assertThat(plain.summaryModel()).isEqualTo("sum");
            assertThat(plain.generationModel()).isEqualTo("gen");
            assertThat(plain.importanceModel()).isEqualTo("gen");
            assertThat(plain.conceptModel()).isEqualTo("gen");
            assertThat(plain.verifyModel()).isEqualTo("gen");

            // 옵션 지정 → 옵션. 빈 문자열은 미지정. importance 미지정이면 슬롯이 덮어쓴 생성 모델을 따른다
            PipelineContext overridden = new PipelineContext(() -> List.of(), "sum", "gen", 1, Map.of(
                    "summaryModelId", " slot-sum ", "generationModelId", "slot-gen", "conceptModelId", "slot-concept",
                    "importanceModelId", "", "verifyModelId", "slot-verify"));
            assertThat(overridden.summaryModel()).isEqualTo("slot-sum");
            assertThat(overridden.generationModel()).isEqualTo("slot-gen");
            assertThat(overridden.importanceModel()).isEqualTo("slot-gen");
            assertThat(overridden.conceptModel()).isEqualTo("slot-concept");
            assertThat(overridden.verifyModel()).isEqualTo("slot-verify");

            // 실행 생성 모델 null + 옵션 없음 → 생성 계열 전부 null (운영 실행은 WorkbenchRunService 가 기본 생성 모델로 채워 넘긴다)
            PipelineContext production = new PipelineContext(() -> List.of(), "sum", null, 1, Map.of());
            assertThat(production.generationModel()).isNull();
            assertThat(production.importanceModel()).isNull();
            assertThat(production.conceptModel()).isNull();
        }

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
