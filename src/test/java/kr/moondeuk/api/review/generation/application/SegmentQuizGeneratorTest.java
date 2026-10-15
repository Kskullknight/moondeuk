package kr.moondeuk.api.review.generation.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import kr.moondeuk.api.review.generation.application.dto.LlmCallRecord;
import kr.moondeuk.api.review.generation.application.dto.SegmentGeneration;
import kr.moondeuk.api.review.generation.application.dto.SegmentImportance;
import kr.moondeuk.api.review.generation.application.dto.SegmentSpec;
import kr.moondeuk.api.review.generation.infrastructure.ai.LlmClient;
import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.chunk.Chunk;
import kr.moondeuk.api.review.quiz.domain.QuizCommand;
import kr.moondeuk.api.support.StackedSummaryPrompts;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;

class SegmentQuizGeneratorTest {

    private LlmClient llmClient;
    private SegmentQuizGenerator generator;

    private static final List<Chunk> CHUNKS = List.of(Chunk.of("청크0"), Chunk.of("청크1"), Chunk.of("청크2"));

    @BeforeEach
    void setUp() {
        llmClient = mock(LlmClient.class);
        generator = new SegmentQuizGenerator(llmClient, StackedSummaryPrompts.realProvider(), 8);
    }

    private static QuizCommand quiz(String question) {
        return new QuizCommand(question, "정답", List.of("정답", "오답1", "오답2", "오답3"));
    }

    private static List<SegmentImportance> ratings(int... weights) {
        List<SegmentImportance> list = new java.util.ArrayList<>();
        for (int i = 0; i < weights.length; i++) {
            list.add(new SegmentImportance(i + 1, weights[i], "근거" + (i + 1)));
        }
        return list;
    }

    @Nested
    class 문항_수_산출 {

        @Test
        void 가중치_비율로_예산을_나누고_동률은_앞_세그먼트가_받는다() {
            assertThat(SegmentQuizGenerator.allocateCounts(List.of(5, 5), 3, 8)).containsExactly(2, 1);
        }

        @Test
        void 최대_잉여_반올림으로_합계가_정확히_예산이_된다() {
            // 비례 [11,8,5,1] → 세그먼트1이 상한 8을 넘겨 3개가 가중치 순 라운드로빈으로 넘어감 → [8,8,7,2]
            assertThat(SegmentQuizGenerator.allocateCounts(List.of(40, 30, 20, 5), 25, 8)).containsExactly(8, 8, 7, 2);
        }

        @Test
        void 상한_없이_보면_비례대로_나뉜다() {
            assertThat(SegmentQuizGenerator.allocateCounts(List.of(40, 30, 20, 5), 25, 100)).containsExactly(11, 8, 5, 1);
        }

        @Test
        void 가중치_0인_세그먼트는_항상_0이다() {
            assertThat(SegmentQuizGenerator.allocateCounts(List.of(3, 0), 5, 8)).containsExactly(5, 0);
        }

        @Test
        void 상한을_넘는_몫은_다른_세그먼트로_넘기고_받을_곳이_없으면_남긴다() {
            assertThat(SegmentQuizGenerator.allocateCounts(List.of(10, 1), 20, 8)).containsExactly(8, 8);
        }

        @Test
        void 가중치가_전부_0이면_균등_배분으로_후퇴한다() {
            assertThat(SegmentQuizGenerator.allocateCounts(List.of(0, 0, 0), 4, 8)).containsExactly(2, 1, 1);
        }

        @Test
        void 후반부_세그먼트도_가중치만큼_반드시_몫을_받는다() {
            // 앞 세그먼트가 아무리 중요해도 뒤가 0이 되지 않는다 (예산이 세그먼트 수보다 크면)
            assertThat(SegmentQuizGenerator.allocateCounts(List.of(10, 10, 10, 2), 25, 8)).containsExactly(8, 8, 8, 1);
        }
    }

    @Nested
    class 생성 {

        @Test
        void 중요도를_평가한_뒤_배분_수만큼_세그먼트_원문으로_생성한다() {
            // given — 세그먼트 [0,2) 가중치 6, [2,3) 가중치 3, 예산 3 → 2 / 1
            when(llmClient.rateSegments(eq("gen-model"), anyString(), anyString(), eq(2))).thenReturn(ratings(6, 3));
            when(llmClient.generateQuizCommandsFromMarkdown(eq("gen-model"), eq("청크0\n\n청크1"), anyString()))
                    .thenReturn(List.of(quiz("q1"), quiz("q2")));
            when(llmClient.generateQuizCommandsFromMarkdown(eq("gen-model"), eq("청크2"), anyString()))
                    .thenReturn(List.of(quiz("q3")));

            // when
            SegmentGeneration result = generator.generate(CHUNKS,
                    List.of(new SegmentSpec(0, 2, "요약A"), new SegmentSpec(2, 3, "요약B")), 3, "gen-model");

            // then
            assertThat(result.segments()).extracting(s -> s.allocated()).containsExactly(2, 1);
            assertThat(result.segments().get(0).weight()).isEqualTo(6);
            assertThat(result.segments().get(0).reason()).isEqualTo("근거1");
            assertThat(result.allQuizzes()).extracting(QuizCommand::question).containsExactly("q1", "q2", "q3");
            assertThat(result.plans().get(1).allocated()).isEqualTo(1);
        }

        @Test
        void 평가_입력은_세그먼트_요약이고_지시문에는_배분_수가_담긴다() {
            // given
            when(llmClient.rateSegments(eq("gen-model"), anyString(), anyString(), anyInt())).thenReturn(ratings(5));
            when(llmClient.generateQuizCommandsFromMarkdown(eq("gen-model"), anyString(), anyString())).thenReturn(List.of(quiz("q")));

            // when
            generator.generate(CHUNKS, List.of(new SegmentSpec(0, 3, "요약A")), 2, "gen-model");

            // then
            ArgumentCaptor<String> ratePrompt = ArgumentCaptor.forClass(String.class);
            verify(llmClient).rateSegments(eq("gen-model"), anyString(), ratePrompt.capture(), eq(1));
            assertThat(ratePrompt.getValue()).contains("요약A").contains("2");
            ArgumentCaptor<String> instruction = ArgumentCaptor.forClass(String.class);
            verify(llmClient).generateQuizCommandsFromMarkdown(eq("gen-model"), anyString(), instruction.capture());
            assertThat(instruction.getValue()).contains("2문제");
        }

        @Test
        void 가중치_0_세그먼트는_생성을_건너뛴다() {
            // given
            when(llmClient.rateSegments(eq("gen-model"), anyString(), anyString(), eq(2))).thenReturn(ratings(0, 5));
            when(llmClient.generateQuizCommandsFromMarkdown(eq("gen-model"), eq("청크2"), anyString())).thenReturn(List.of(quiz("q")));

            // when
            SegmentGeneration result = generator.generate(CHUNKS,
                    List.of(new SegmentSpec(0, 2, "A"), new SegmentSpec(2, 3, "B")), 5, "gen-model");

            // then
            verify(llmClient, never()).generateQuizCommandsFromMarkdown(eq("gen-model"), eq("청크0\n\n청크1"), anyString());
            assertThat(result.segments().get(0).allocated()).isZero();
            assertThat(result.segments().get(0).quizCount()).isZero();
            assertThat(result.allQuizzes()).hasSize(1);
        }

        @Test
        void 생성이_배분_수보다_많으면_잘라낸다() {
            // given
            when(llmClient.rateSegments(eq("gen-model"), anyString(), anyString(), anyInt())).thenReturn(ratings(5));
            when(llmClient.generateQuizCommandsFromMarkdown(eq("gen-model"), anyString(), anyString()))
                    .thenReturn(List.of(quiz("q1"), quiz("q2")));

            // when
            SegmentGeneration result = generator.generate(CHUNKS, List.of(new SegmentSpec(0, 3, "A")), 1, "gen-model");

            // then
            assertThat(result.segments().get(0).quizzes()).hasSize(1);
            assertThat(result.segments().get(0).quizCount()).isEqualTo(1);
        }

        @Test
        void 호출_기록에_평가_1회와_세그먼트별_생성이_남는다() {
            // given
            when(llmClient.rateSegments(eq("gen-model"), anyString(), anyString(), eq(2))).thenReturn(ratings(5, 0));
            when(llmClient.generateQuizCommandsFromMarkdown(eq("gen-model"), anyString(), anyString())).thenReturn(List.of(quiz("q")));

            // when
            SegmentGeneration result = generator.generate(CHUNKS,
                    List.of(new SegmentSpec(0, 2, "A"), new SegmentSpec(2, 3, "B")), 3, "gen-model");

            // then
            assertThat(result.calls()).extracting(LlmCallRecord::kind).containsExactly("allocate", "generate");
            assertThat(result.calls().get(1).segment()).isEqualTo(1);
        }

        @Test
        void 생성_모델이_지정되면_평가와_생성_모두_그_모델로_호출하고_기록에_남긴다() {
            // given
            when(llmClient.rateSegments(eq("gen-model"), anyString(), anyString(), eq(1))).thenReturn(ratings(5));
            when(llmClient.generateQuizCommandsFromMarkdown(eq("gen-model"), anyString(), anyString()))
                    .thenReturn(List.of(quiz("q")));

            // when
            SegmentGeneration result = generator.generate(CHUNKS, List.of(new SegmentSpec(0, 3, "A")), 3, "gen-model");

            // then
            assertThat(result.allQuizzes()).hasSize(1);
            assertThat(result.calls()).extracting(LlmCallRecord::modelId).containsExactly("gen-model", "gen-model");
        }

        @Test
        void 중요도_모델을_따로_지정하면_평가만_그_모델로_호출하고_생성은_생성_모델이다() {
            // given
            when(llmClient.rateSegments(eq("imp-model"), anyString(), anyString(), eq(1))).thenReturn(ratings(5));
            when(llmClient.generateQuizCommandsFromMarkdown(eq("gen-model"), anyString(), anyString()))
                    .thenReturn(List.of(quiz("q")));

            // when
            SegmentGeneration result = generator.generate(CHUNKS, List.of(new SegmentSpec(0, 3, "A")), 3,
                    "gen-model", "imp-model");

            // then
            assertThat(result.allQuizzes()).hasSize(1);
            assertThat(result.calls()).extracting(LlmCallRecord::modelId).containsExactly("imp-model", "gen-model");
            verify(llmClient, never()).rateSegments(eq("gen-model"), anyString(), anyString(), anyInt());
        }
    }

    // 비례 생성 — 중요도 평가(LLM) 없이 세그먼트 글자 수를 가중치로 예산을 나누고 원문으로 바로 생성한다 (워크벤치 문장 파이프라인).
    @Nested
    class 비례_생성 {

        private static final List<Chunk> SIZED = List.of(
                Chunk.of("가".repeat(30)), Chunk.of("나".repeat(10)), Chunk.of("다".repeat(20)));

        @Test
        void 중요도_평가_없이_글자_수_비례로_배분하고_세그먼트_원문으로_생성한다() {
            // given — [0,1) 30자, [1,3) 30자, 예산 4 → 2 / 2
            when(llmClient.generateQuizCommandsFromMarkdown(eq("gen-model"), eq("가".repeat(30)), anyString()))
                    .thenReturn(List.of(quiz("q1"), quiz("q2")));
            when(llmClient.generateQuizCommandsFromMarkdown(eq("gen-model"), eq("나".repeat(10) + "\n\n" + "다".repeat(20)), anyString()))
                    .thenReturn(List.of(quiz("q3"), quiz("q4")));

            // when
            SegmentGeneration result = generator.generateProportional(SIZED,
                    List.of(new SegmentSpec(0, 1, ""), new SegmentSpec(1, 3, "")), 4, "gen-model");

            // then
            verify(llmClient, never()).rateSegments(anyString(), anyString(), anyString(), anyInt());
            assertThat(result.segments()).extracting(s -> s.allocated()).containsExactly(2, 2);
            assertThat(result.segments()).extracting(s -> s.weight()).containsExactly(0, 0);
            assertThat(result.segments()).extracting(s -> s.reason()).containsOnlyNulls();
            assertThat(result.allQuizzes()).extracting(QuizCommand::question).containsExactly("q1", "q2", "q3", "q4");
        }

        @Test
        void 지시문은_배분_수_지시만이고_다른_세그먼트_맥락은_붙지_않는다() {
            // given
            when(llmClient.generateQuizCommandsFromMarkdown(eq("gen-model"), anyString(), anyString()))
                    .thenReturn(List.of(quiz("q")));

            // when
            generator.generateProportional(SIZED, List.of(new SegmentSpec(0, 3, "")), 3, "gen-model");

            // then
            ArgumentCaptor<String> instruction = ArgumentCaptor.forClass(String.class);
            verify(llmClient).generateQuizCommandsFromMarkdown(eq("gen-model"), anyString(), instruction.capture());
            assertThat(instruction.getValue()).isEqualTo(StackedSummaryPrompts.realProvider().countInstruction(3));
        }

        @Test
        void 몫이_0인_세그먼트는_생성을_건너뛰고_기록에는_생성만_남는다() {
            // given — 30자 vs 10자, 예산 1 → 1 / 0
            when(llmClient.generateQuizCommandsFromMarkdown(eq("gen-model"), eq("가".repeat(30)), anyString()))
                    .thenReturn(List.of(quiz("q1")));

            // when
            SegmentGeneration result = generator.generateProportional(SIZED,
                    List.of(new SegmentSpec(0, 1, ""), new SegmentSpec(1, 2, "")), 1, "gen-model");

            // then
            verify(llmClient, never()).generateQuizCommandsFromMarkdown(eq("gen-model"), eq("나".repeat(10)), anyString());
            assertThat(result.segments()).extracting(s -> s.allocated()).containsExactly(1, 0);
            assertThat(result.segments().get(1).quizzes()).isEmpty();
            assertThat(result.calls()).extracting(LlmCallRecord::kind).containsExactly("generate");
            assertThat(result.calls().get(0).segment()).isEqualTo(1);
        }

        @Test
        void 세그먼트당_상한은_비례_배분에도_적용된다() {
            // given — 상한 8, 단일 세그먼트에 예산 10 → 8
            when(llmClient.generateQuizCommandsFromMarkdown(eq("gen-model"), anyString(), anyString()))
                    .thenReturn(List.of(quiz("q")));

            // when
            SegmentGeneration result = generator.generateProportional(SIZED, List.of(new SegmentSpec(0, 3, "")), 10,
                    "gen-model");

            // then
            assertThat(result.segments().get(0).allocated()).isEqualTo(8);
        }
    }
}
