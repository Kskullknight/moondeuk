package kr.moondeuk.api.review.workbench.application.pipeline;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import kr.moondeuk.api.review.generation.application.SegmentQuizGenerator;
import kr.moondeuk.api.review.generation.application.dto.LlmCallRecord;
import kr.moondeuk.api.review.generation.application.dto.SegmentGeneration;
import kr.moondeuk.api.review.generation.application.dto.SegmentGeneration.SegmentQuizzes;
import kr.moondeuk.api.review.generation.application.dto.SegmentSpec;
import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.chunk.Chunk;
import kr.moondeuk.api.review.quiz.domain.QuizCommand;
import kr.moondeuk.api.review.workbench.application.SegmentSummarizer;
import kr.moondeuk.api.review.workbench.application.SegmentSummarizer.SummaryBatch;
import kr.moondeuk.api.review.workbench.domain.PipelineResult;
import kr.moondeuk.api.review.workbench.domain.Provenance;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;
import java.util.Map;

class SemanticPipelineTest {

    private static final float[] X = {1f, 0f};
    private static final float[] Y = {0f, 1f};
    // 청크 4개(각 10자). 임베딩 X X Y Y → 거리 [0,1,0] → target 20이면 k=2 → 청크1|청크2에서 절단
    private static final List<Chunk> CHUNKS = List.of(Chunk.of("가".repeat(10)), Chunk.of("나".repeat(10)),
            Chunk.of("다".repeat(10)), Chunk.of("라".repeat(10)));

    private static QuizCommand quiz(String question) {
        return new QuizCommand(question, "정답", List.of("정답", "오답1", "오답2", "오답3"));
    }

    @Test
    void 공유_임베딩으로_경계를_정하고_요약_후_공통_꼬리로_생성하며_관측값을_메타에_남긴다() {
        // given
        SegmentSummarizer summarizer = mock(SegmentSummarizer.class);
        SegmentQuizGenerator generator = mock(SegmentQuizGenerator.class);
        when(summarizer.summarizeAll(eq(CHUNKS), anyList(), eq("model")))
                .thenReturn(new SummaryBatch(List.of("s1", "s2"),
                        List.of(new LlmCallRecord("summary", 1, "model", 1, 1, 1L))));
        when(generator.generate(eq(CHUNKS), anyList(), eq(25), eq("gen-model"), eq("gen-model"))).thenReturn(new SegmentGeneration(
                List.of(new SegmentQuizzes(1, 0, 2, 5, "r", 1, List.of(quiz("q1"))),
                        new SegmentQuizzes(2, 2, 4, 5, "r", 1, List.of(quiz("q2")))),
                List.of(new LlmCallRecord("allocate", null, null, 1, 1, 1L))));
        PipelineContext context = new PipelineContext(() -> List.of(X, X, Y, Y), "model", "gen-model", 25, Map.of());

        // when
        PipelineResult result = new SemanticPipeline(summarizer, generator, 20, 100, 1).run(CHUNKS, context);

        // then
        ArgumentCaptor<List<SegmentSpec>> specs = ArgumentCaptor.forClass(List.class);
        verify(generator).generate(eq(CHUNKS), specs.capture(), eq(25), eq("gen-model"), eq("gen-model"));
        assertThat(specs.getValue()).extracting(SegmentSpec::chunkStart).containsExactly(0, 2);
        assertThat(specs.getValue()).extracting(SegmentSpec::chunkEnd).containsExactly(2, 4);
        assertThat(specs.getValue()).extracting(SegmentSpec::allocationInput).containsExactly("s1", "s2");
        assertThat(result.quizzes()).extracting(PipelineResult.GeneratedQuiz::provenance)
                .containsExactly(new Provenance(0, 2), new Provenance(2, 4));
        assertThat(result.steps()).extracting(LlmCallRecord::kind).containsExactly("summary", "allocate");
        assertThat(result.meta()).containsKeys("distances", "initialCuts", "finalCuts", "median", "mad",
                "oversizedSegments", "targetChars", "maxChars", "minChars");
        assertThat((List<Integer>) result.meta().get("finalCuts")).containsExactly(1);
        assertThat(result.meta().get("targetChars")).isEqualTo(20);
    }

    @Test
    void 요청_옵션이_세그먼트_크기_기본값을_덮어쓴다() {
        // given — 옵션 target 100이면 k=1이라 세그먼트 1개
        SegmentSummarizer summarizer = mock(SegmentSummarizer.class);
        SegmentQuizGenerator generator = mock(SegmentQuizGenerator.class);
        when(summarizer.summarizeAll(eq(CHUNKS), anyList(), eq("model")))
                .thenReturn(new SummaryBatch(List.of("s"), List.of()));
        when(generator.generate(eq(CHUNKS), anyList(), eq(25), isNull(), isNull())).thenReturn(new SegmentGeneration(
                List.of(new SegmentQuizzes(1, 0, 4, 5, "r", 1, List.of(quiz("q")))), List.of()));
        PipelineContext context = new PipelineContext(() -> List.of(X, X, Y, Y), "model", null, 25,
                Map.of("targetChars", 100, "maxChars", 200));

        // when
        PipelineResult result = new SemanticPipeline(summarizer, generator, 20, 100, 1).run(CHUNKS, context);

        // then
        assertThat(result.groups()).hasSize(1);
        assertThat(result.meta().get("targetChars")).isEqualTo(100);
        assertThat(new SemanticPipeline(summarizer, generator, 20, 100, 1).id()).isEqualTo("semantic");
    }

    @Test
    void 슬롯_옵션의_요약_중요도_모델이_실행_기본_모델을_덮어쓴다() {
        // given — 요약은 slot-sum, 중요도는 slot-imp, 생성은 실행 모델 gen-model 그대로
        SegmentSummarizer summarizer = mock(SegmentSummarizer.class);
        SegmentQuizGenerator generator = mock(SegmentQuizGenerator.class);
        when(summarizer.summarizeAll(eq(CHUNKS), anyList(), eq("slot-sum")))
                .thenReturn(new SummaryBatch(List.of("s"), List.of()));
        when(generator.generate(eq(CHUNKS), anyList(), eq(25), eq("gen-model"), eq("slot-imp")))
                .thenReturn(new SegmentGeneration(
                        List.of(new SegmentQuizzes(1, 0, 4, 5, "r", 1, List.of(quiz("q")))), List.of()));
        PipelineContext context = new PipelineContext(() -> List.of(X, X, Y, Y), "model", "gen-model", 25,
                Map.of("targetChars", 100, "summaryModelId", "slot-sum", "importanceModelId", "slot-imp"));

        // when
        PipelineResult result = new SemanticPipeline(summarizer, generator, 20, 100, 1).run(CHUNKS, context);

        // then
        assertThat(result.quizzes()).hasSize(1);
        verify(summarizer).summarizeAll(eq(CHUNKS), anyList(), eq("slot-sum"));
        verify(generator).generate(eq(CHUNKS), anyList(), eq(25), eq("gen-model"), eq("slot-imp"));
    }
}
