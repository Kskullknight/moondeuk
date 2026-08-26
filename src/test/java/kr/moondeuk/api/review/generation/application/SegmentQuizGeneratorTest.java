package kr.moondeuk.api.review.generation.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import kr.moondeuk.api.review.generation.application.dto.LlmCallRecord;
import kr.moondeuk.api.review.generation.application.dto.SegmentGeneration;
import kr.moondeuk.api.review.generation.application.dto.SegmentSpec;
import kr.moondeuk.api.review.generation.infrastructure.ai.LlmClient;
import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.chunk.Chunk;
import kr.moondeuk.api.review.quiz.domain.QuizCommand;
import kr.moondeuk.api.support.StackedSummaryPrompts;
import org.junit.jupiter.api.BeforeEach;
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
        generator = new SegmentQuizGenerator(llmClient, StackedSummaryPrompts.realProvider());
    }

    private static QuizCommand quiz(String question) {
        return new QuizCommand(question, "정답", List.of("정답", "오답1", "오답2", "오답3"));
    }

    @Test
    void 세그먼트_원문을_이어붙여_키워드_수만큼_생성한다() {
        // given — 세그먼트 [0,2), [2,3). 배분: 2개 / 1개
        when(llmClient.allocateQuizKeywords(anyString(), anyString(), eq(2)))
                .thenReturn(List.of(List.of("k1", "k2"), List.of("k3")));
        when(llmClient.generateQuizCommandsFromMarkdown(eq("청크0\n\n청크1"), anyString()))
                .thenReturn(List.of(quiz("q1"), quiz("q2")));
        when(llmClient.generateQuizCommandsFromMarkdown(eq("청크2"), anyString()))
                .thenReturn(List.of(quiz("q3")));

        // when
        SegmentGeneration result = generator.generate(CHUNKS,
                List.of(new SegmentSpec(0, 2, "요약A"), new SegmentSpec(2, 3, "요약B")), 30);

        // then
        assertThat(result.segments()).hasSize(2);
        assertThat(result.segments().get(0).quizzes()).extracting(QuizCommand::question).containsExactly("q1", "q2");
        assertThat(result.segments().get(0).chunkStart()).isZero();
        assertThat(result.segments().get(0).chunkEnd()).isEqualTo(2);
        assertThat(result.segments().get(1).keywords()).containsExactly("k3");
        assertThat(result.allQuizzes()).extracting(QuizCommand::question).containsExactly("q1", "q2", "q3");
    }

    @Test
    void 배분_입력은_세그먼트_요약이고_지시문에는_문항_수가_담긴다() {
        // given
        when(llmClient.allocateQuizKeywords(anyString(), anyString(), anyInt()))
                .thenReturn(List.of(List.of("k1", "k2")));
        when(llmClient.generateQuizCommandsFromMarkdown(anyString(), anyString())).thenReturn(List.of(quiz("q")));

        // when
        generator.generate(CHUNKS, List.of(new SegmentSpec(0, 3, "요약A")), 30);

        // then
        ArgumentCaptor<String> allocateUser = ArgumentCaptor.forClass(String.class);
        verify(llmClient).allocateQuizKeywords(anyString(), allocateUser.capture(), eq(1));
        assertThat(allocateUser.getValue()).contains("요약A").contains("30");
        ArgumentCaptor<String> instruction = ArgumentCaptor.forClass(String.class);
        verify(llmClient).generateQuizCommandsFromMarkdown(anyString(), instruction.capture());
        assertThat(instruction.getValue()).contains("2");
    }

    @Test
    void 키워드가_없는_세그먼트는_생성을_건너뛴다() {
        // given
        when(llmClient.allocateQuizKeywords(anyString(), anyString(), eq(2)))
                .thenReturn(List.of(List.of(), List.of("k")));
        when(llmClient.generateQuizCommandsFromMarkdown(eq("청크2"), anyString())).thenReturn(List.of(quiz("q")));

        // when
        SegmentGeneration result = generator.generate(CHUNKS,
                List.of(new SegmentSpec(0, 2, "A"), new SegmentSpec(2, 3, "B")), 30);

        // then
        verify(llmClient, never()).generateQuizCommandsFromMarkdown(eq("청크0\n\n청크1"), anyString());
        assertThat(result.segments().get(0).quizzes()).isEmpty();
        assertThat(result.segments().get(0).quizCount()).isZero();
        assertThat(result.allQuizzes()).hasSize(1);
    }

    @Test
    void 배분이_예산을_초과하면_세그먼트별로_비례_축소한다() {
        // given — 예산 3, 배분 2+3 → 1.2 / 1.8 → 바닥 1+1, 남은 1개는 소수부가 큰 세그먼트2로
        when(llmClient.allocateQuizKeywords(anyString(), anyString(), eq(2)))
                .thenReturn(List.of(List.of("a", "b"), List.of("c", "d", "e")));
        when(llmClient.generateQuizCommandsFromMarkdown(anyString(), anyString())).thenReturn(List.of(quiz("q")));

        // when
        SegmentGeneration result = generator.generate(CHUNKS,
                List.of(new SegmentSpec(0, 2, "A"), new SegmentSpec(2, 3, "B")), 3);

        // then
        assertThat(result.segments().get(0).keywords()).containsExactly("a");
        assertThat(result.segments().get(1).keywords()).containsExactly("c", "d");
    }

    @Test
    void 비례_축소는_뒤_세그먼트를_통째로_비우지_않는다() {
        // given — 예산 25, 배분 [40, 30, 20, 5] (합 95) — 실측 케이스. 앞에서부터 소진하면 [25,0,0,0]이 된다
        List<List<String>> huge = List.of(keywords(40), keywords(30), keywords(20), keywords(5));

        // when
        List<List<String>> kept = SegmentQuizGenerator.enforceBudget(huge, 25);

        // then — 40/95*25=10.5, 30/95*25=7.9, 20/95*25=5.3, 5/95*25=1.3 → 10+7+5+1=23, 남은 2는 소수부 순(0.9, 0.5)
        assertThat(kept).extracting(List::size).containsExactly(11, 8, 5, 1);
    }

    @Test
    void 배분이_예산_이하면_그대로_둔다() {
        List<List<String>> ok = List.of(keywords(2), keywords(3));
        assertThat(SegmentQuizGenerator.enforceBudget(ok, 5)).isEqualTo(ok);
    }

    private static List<String> keywords(int n) {
        return java.util.stream.IntStream.range(0, n).mapToObj(i -> "k" + i).toList();
    }

    @Test
    void 생성이_키워드_수보다_많으면_잘라낸다() {
        // given
        when(llmClient.allocateQuizKeywords(anyString(), anyString(), anyInt())).thenReturn(List.of(List.of("k")));
        when(llmClient.generateQuizCommandsFromMarkdown(anyString(), anyString()))
                .thenReturn(List.of(quiz("q1"), quiz("q2")));

        // when
        SegmentGeneration result = generator.generate(CHUNKS, List.of(new SegmentSpec(0, 3, "A")), 30);

        // then
        assertThat(result.segments().get(0).quizzes()).hasSize(1);
        assertThat(result.segments().get(0).quizCount()).isEqualTo(1);
    }

    @Test
    void 호출_기록에_배분_1회와_세그먼트별_생성이_남는다() {
        // given
        when(llmClient.allocateQuizKeywords(anyString(), anyString(), eq(2)))
                .thenReturn(List.of(List.of("a"), List.of()));
        when(llmClient.generateQuizCommandsFromMarkdown(anyString(), anyString())).thenReturn(List.of(quiz("q")));

        // when
        SegmentGeneration result = generator.generate(CHUNKS,
                List.of(new SegmentSpec(0, 2, "A"), new SegmentSpec(2, 3, "B")), 30);

        // then — 생성은 키워드 있는 세그먼트(1번)만
        assertThat(result.calls()).extracting(LlmCallRecord::kind).containsExactly("allocate", "generate");
        assertThat(result.calls().get(1).segment()).isEqualTo(1);
        assertThat(result.calls().get(1).inputTokens()).isPositive();
    }

    @Test
    void 생성_모델이_지정되면_배분과_생성_모두_그_모델로_호출하고_기록에_남긴다() {
        // given
        when(llmClient.allocateQuizKeywords(eq("gen-model"), anyString(), anyString(), eq(1)))
                .thenReturn(List.of(List.of("k")));
        when(llmClient.generateQuizCommandsFromMarkdown(eq("gen-model"), anyString(), anyString()))
                .thenReturn(List.of(quiz("q")));

        // when
        SegmentGeneration result = generator.generate(CHUNKS, List.of(new SegmentSpec(0, 3, "A")), 30, "gen-model");

        // then
        assertThat(result.allQuizzes()).hasSize(1);
        assertThat(result.calls()).extracting(LlmCallRecord::modelId).containsExactly("gen-model", "gen-model");
        verify(llmClient, never()).allocateQuizKeywords(anyString(), anyString(), anyInt());
        verify(llmClient, never()).generateQuizCommandsFromMarkdown(anyString(), anyString());
    }

    @Test
    void 세그먼트_계획에는_생성_문항_수가_기록된다() {
        // given
        when(llmClient.allocateQuizKeywords(anyString(), anyString(), anyInt()))
                .thenReturn(List.of(List.of("a", "b")));
        when(llmClient.generateQuizCommandsFromMarkdown(anyString(), anyString()))
                .thenReturn(List.of(quiz("q1"), quiz("q2")));

        // when
        SegmentGeneration result = generator.generate(CHUNKS, List.of(new SegmentSpec(0, 3, "A")), 30);

        // then
        assertThat(result.plans()).hasSize(1);
        assertThat(result.plans().get(0).quizCount()).isEqualTo(2);
        assertThat(result.plans().get(0).keywords()).containsExactly("a", "b");
    }
}
