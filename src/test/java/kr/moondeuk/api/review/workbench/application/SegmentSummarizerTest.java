package kr.moondeuk.api.review.workbench.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import kr.moondeuk.api.review.generation.infrastructure.ai.LlmClient;
import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.chunk.Chunk;
import kr.moondeuk.api.support.StackedSummaryPrompts;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.core.task.SyncTaskExecutor;

import java.util.List;

class SegmentSummarizerTest {

    private static final String MODEL = "test.summary-model";
    private static final List<Chunk> CHUNKS = List.of(Chunk.of("가".repeat(10)), Chunk.of("나".repeat(10)),
            Chunk.of("다".repeat(10)));

    private LlmClient llmClient;

    @BeforeEach
    void setUp() {
        llmClient = mock(LlmClient.class);
        when(llmClient.summarize(eq(MODEL), anyString(), anyString(), anyInt()))
                .thenAnswer(inv -> "요약:" + ((String) inv.getArgument(2)).hashCode());
    }

    private SegmentSummarizer summarizer(int maxInputTokens) {
        return new SegmentSummarizer(llmClient, StackedSummaryPrompts.realProvider(), new SyncTaskExecutor(),
                new kr.moondeuk.api.review.generation.infrastructure.ai.BedrockConcurrencyLimiter(8), maxInputTokens, 0.5);
    }

    @Test
    void 세그먼트마다_원문을_이어붙여_요약하고_순서를_보존한다() {
        // when
        SegmentSummarizer.SummaryBatch batch = summarizer(100_000)
                .summarizeAll(CHUNKS, List.of(new int[]{0, 2}, new int[]{2, 3}), MODEL);

        // then
        ArgumentCaptor<String> prompts = ArgumentCaptor.forClass(String.class);
        verify(llmClient, org.mockito.Mockito.times(2)).summarize(eq(MODEL), anyString(), prompts.capture(), anyInt());
        assertThat(prompts.getAllValues().get(0)).contains("가".repeat(10) + "\n\n" + "나".repeat(10));
        assertThat(prompts.getAllValues().get(1)).contains("다".repeat(10)).doesNotContain("가");
        assertThat(batch.summaries()).hasSize(2);
        assertThat(batch.calls()).extracting(c -> c.segment()).containsExactly(1, 2);
        assertThat(batch.calls()).allSatisfy(c -> assertThat(c.kind()).isEqualTo("summary"));
    }

    @Test
    void 요약_목표_길이는_세그먼트_문자_수에_배율을_곱한다() {
        // when — (10 + 구분자 2 + 10)자 × 0.5 = 11자
        summarizer(100_000).summarizeAll(CHUNKS, List.of(new int[]{0, 2}), MODEL);

        // then
        ArgumentCaptor<String> prompt = ArgumentCaptor.forClass(String.class);
        verify(llmClient).summarize(eq(MODEL), anyString(), prompt.capture(), eq(512));
        assertThat(prompt.getValue()).contains("11자");
    }

    @Test
    void 세그먼트가_입력_마진을_넘으면_호출_없이_중단한다() {
        // when & then — 한글 20자 ≈ 10토큰 > 마진 5
        assertThatThrownBy(() -> summarizer(5).summarizeAll(CHUNKS, List.of(new int[]{0, 2}), MODEL))
                .isInstanceOf(IllegalStateException.class);
        verify(llmClient, never()).summarize(anyString(), anyString(), anyString(), anyInt());
    }
}
