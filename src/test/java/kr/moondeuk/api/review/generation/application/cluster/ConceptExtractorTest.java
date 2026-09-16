package kr.moondeuk.api.review.generation.application.cluster;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.times;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.when;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import kr.moondeuk.api.review.generation.application.dto.ConceptExtraction;
import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.chunk.Chunk;
import kr.moondeuk.api.review.generation.infrastructure.ai.LlmClient;
import kr.moondeuk.api.review.generation.infrastructure.ai.BedrockConcurrencyLimiter;
import org.springframework.core.task.SyncTaskExecutor;
import kr.moondeuk.api.support.ClusterPrompts;

class ConceptExtractorTest {

    private static final List<Chunk> CHUNKS = List.of(Chunk.of("첫 청크"), Chunk.of("둘째 청크"));

    private static ConceptExtractor extractor(LlmClient llmClient, int maxInputTokens) {
        return new ConceptExtractor(llmClient, ClusterPrompts.realProvider(), new SyncTaskExecutor(),
                new BedrockConcurrencyLimiter(8), maxInputTokens);
    }

    @Test
    void 마진_안이면_그룹_하나를_요약해_학습_목표로_쓰고_병합_호출은_없다() {
        LlmClient llmClient = mock(LlmClient.class);
        when(llmClient.summarize(eq("sum-model"), anyString(), anyString(), anyInt())).thenReturn(" 목표 요약 ");

        ConceptExtractor.LearningGoal goal = extractor(llmClient, 100_000)
                .learningGoalFromSummaries(CHUNKS, "sum-model");

        ArgumentCaptor<String> prompt = ArgumentCaptor.forClass(String.class);
        verify(llmClient).summarize(eq("sum-model"), anyString(), prompt.capture(), anyInt());
        assertThat(prompt.getValue()).contains("첫 청크\n\n둘째 청크");
        assertThat(goal.text()).isEqualTo("목표 요약");
        assertThat(goal.calls()).hasSize(1);
        assertThat(goal.calls().get(0).kind()).isEqualTo("summary");
        assertThat(goal.calls().get(0).segment()).isEqualTo(1);
        verify(llmClient, never()).extractConcepts(any(), anyString(), anyString());
    }

    @Test
    void 마진을_넘으면_청크를_그룹으로_나눠_병렬_요약하고_길면_한_번_더_합친다() {
        // given — 청크 3개(각 ≈100토큰), 마진 140 → 그룹 [0],[1],[2]. 부분 요약이 길어(600자×3) 병합 호출 발생
        List<Chunk> chunks = List.of(Chunk.of("가".repeat(200)), Chunk.of("나".repeat(200)), Chunk.of("다".repeat(200)));
        LlmClient llmClient = mock(LlmClient.class);
        // 원문 그룹(가/나/다 포함) → 긴 부분 요약 "PART…", 병합 입력(부분 요약들만) → "합친 요약"
        when(llmClient.summarize(eq("sum-model"), anyString(), anyString(), anyInt()))
                .thenAnswer(inv -> {
                    String prompt = inv.getArgument(2);
                    boolean raw = prompt.contains("가가가") || prompt.contains("나나나") || prompt.contains("다다다");
                    return raw ? "PART".repeat(200) : "합친 요약";
                });

        ConceptExtractor.LearningGoal goal = extractor(llmClient, 140).learningGoalFromSummaries(chunks, "sum-model");

        verify(llmClient, times(4)).summarize(eq("sum-model"), anyString(), anyString(), anyInt());
        assertThat(goal.text()).isEqualTo("합친 요약");
        assertThat(goal.calls()).hasSize(4);
        assertThat(goal.calls().get(3).segment()).isNull();
    }

    @Test
    void 청크를_이어붙인_전문으로_지정_모델에_추출을_요청하고_호출을_기록한다() {
        // given
        LlmClient llmClient = mock(LlmClient.class);
        when(llmClient.extractConcepts(eq("gen-model"), anyString(), anyString()))
                .thenReturn(new ConceptExtraction("목표", List.of("A: 정의", " ", "B: 정의")));
        ConceptExtractor extractor = extractor(llmClient, 100_000);

        // when
        ConceptExtractor.Extraction extraction = extractor.extract(CHUNKS, "gen-model");

        // then
        ArgumentCaptor<String> prompt = ArgumentCaptor.forClass(String.class);
        verify(llmClient).extractConcepts(eq("gen-model"), anyString(), prompt.capture());
        assertThat(prompt.getValue()).contains("첫 청크\n\n둘째 청크");
        assertThat(extraction.learningGoal()).isEqualTo("목표");
        assertThat(extraction.concepts()).containsExactly("A: 정의", "B: 정의");
        assertThat(extraction.call().kind()).isEqualTo("extract");
        assertThat(extraction.call().modelId()).isEqualTo("gen-model");
        assertThat(extraction.call().inputTokens()).isPositive();
    }

    @Test
    void 입력이_토큰_마진을_넘으면_호출_없이_실패한다() {
        LlmClient llmClient = mock(LlmClient.class);
        ConceptExtractor extractor = extractor(llmClient, 10);

        assertThatThrownBy(() -> extractor.extract(CHUNKS, null))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("토큰 마진");
        verify(llmClient, never()).extractConcepts(any(), anyString(), anyString());
    }

    @Test
    void fitsExtraction은_추출_프롬프트_포함_추정_토큰이_마진_이하일_때만_true다() {
        LlmClient llmClient = mock(LlmClient.class);
        ConceptExtractor small = new ConceptExtractor(llmClient, ClusterPrompts.realProvider(), new SyncTaskExecutor(),
                new BedrockConcurrencyLimiter(8), 50);
        assertThat(small.fitsExtraction(List.of(Chunk.of("짧은 글")))).isFalse(); // 프롬프트 오버헤드만으로 50 초과
        ConceptExtractor large = new ConceptExtractor(llmClient, ClusterPrompts.realProvider(), new SyncTaskExecutor(),
                new BedrockConcurrencyLimiter(8), 100_000);
        assertThat(large.fitsExtraction(List.of(Chunk.of("짧은 글")))).isTrue();
    }
}
