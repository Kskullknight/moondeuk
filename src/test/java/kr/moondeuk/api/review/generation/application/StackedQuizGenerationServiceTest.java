package kr.moondeuk.api.review.generation.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import kr.moondeuk.api.review.generation.application.dto.StackedGenerationResult;
import kr.moondeuk.api.review.generation.infrastructure.ai.LlmClient;
import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.chunk.Chunk;
import kr.moondeuk.api.review.quiz.domain.QuizCommand;
import kr.moondeuk.api.support.StackedSummaryPrompts;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;

class StackedQuizGenerationServiceTest {

    private static final String MEMBER = "member-1";
    private static final String FILE = "file-1";
    private static final String MODEL = "test.summary-model";

    private SplitPreviewService splitPreviewService;
    private LlmClient llmClient;
    private StackedQuizGenerationService service;

    @BeforeEach
    void setUp() {
        splitPreviewService = mock(SplitPreviewService.class);
        llmClient = mock(LlmClient.class);
        service = newService(100_000);
    }

    private StackedQuizGenerationService newService(int maxInputTokens) {
        return new StackedQuizGenerationService(splitPreviewService, llmClient,
                StackedSummaryPrompts.realProvider(), maxInputTokens);
    }

    private void givenChunks(String... texts) {
        List<Chunk> chunks = Arrays.stream(texts).map(Chunk::of).toList();
        when(splitPreviewService.preview(MEMBER, FILE, null, null, null)).thenReturn(chunks);
    }

    private static QuizCommand quiz() {
        return new QuizCommand("질문?", "정답", List.of("정답", "오답1", "오답2", "오답3"));
    }

    @Test
    void 청크가_하나면_요약_없이_바로_생성한다() {
        givenChunks("전체 내용");
        when(llmClient.generateQuizCommandsFromMarkdown("전체 내용")).thenReturn(List.of(quiz()));

        StackedGenerationResult result = service.generate(MEMBER, FILE, MODEL);

        assertThat(result.chunkCount()).isEqualTo(1);
        assertThat(result.steps()).isEmpty();
        assertThat(result.quizzes()).hasSize(1);
        verify(llmClient, never()).summarize(anyString(), anyString(), anyString());
    }

    @Test
    void 청크_3개면_요약_2회_후_최종_요약으로_한_번만_생성한다() {
        givenChunks("청크1", "청크2", "청크3");
        when(llmClient.summarize(eq(MODEL), anyString(), anyString()))
                .thenReturn("요약12", "요약123");
        when(llmClient.generateQuizCommandsFromMarkdown("요약123")).thenReturn(List.of(quiz()));

        StackedGenerationResult result = service.generate(MEMBER, FILE, MODEL);

        assertThat(result.chunkCount()).isEqualTo(3);
        assertThat(result.steps()).hasSize(2);
        assertThat(result.steps().get(1).summary()).isEqualTo("요약123");
        assertThat(result.quizzes()).hasSize(1);
        // 청킹 결과 전체가 하나의 롤링으로 적층된다 — 중간 생성 없음 (세그먼트 분할 제외 결정)
        verify(llmClient).generateQuizCommandsFromMarkdown(anyString());
    }

    @Test
    void 단계별_메타데이터에_모델과_추정_토큰이_기록된다() {
        givenChunks("청크1", "청크2");
        when(llmClient.summarize(eq(MODEL), anyString(), anyString())).thenReturn("요약12");
        when(llmClient.generateQuizCommandsFromMarkdown(any())).thenReturn(List.of(quiz()));

        StackedGenerationResult result = service.generate(MEMBER, FILE, MODEL);

        assertThat(result.steps()).hasSize(1);
        assertThat(result.steps().get(0).step()).isEqualTo(1);
        assertThat(result.steps().get(0).modelId()).isEqualTo(MODEL);
        assertThat(result.steps().get(0).inputTokens()).isPositive();
        assertThat(result.steps().get(0).outputTokens()).isPositive();
    }

    @Test
    void 토큰_마진_초과_시_재압축을_한_번_시도하고_그래도_초과면_중단한다() {
        // 마진을 아주 작게 잡아 초과를 강제한다 — 재압축 결과도 마진(10토큰)을 넘는 길이로 응답
        service = newService(10);
        givenChunks("청크1", "청크2", "청크3");
        when(llmClient.summarize(eq(MODEL), anyString(), anyString()))
                .thenReturn("아주 긴 요약이 나왔다고 가정하는 응답",
                        "재압축을 했는데도 여전히 마진을 크게 넘는 매우 긴 압축 결과가 반환되었다고 가정하는 응답 문자열");

        assertThatThrownBy(() -> service.generate(MEMBER, FILE, MODEL))
                .isInstanceOf(IllegalStateException.class);
        // 첫 요약 + 재압축 — 최소 2회 호출됐어야 한다
        verify(llmClient, atLeast(2)).summarize(eq(MODEL), anyString(), anyString());
        verify(llmClient, never()).generateQuizCommandsFromMarkdown(anyString());
    }

    @Test
    void 첫_두_청크가_마진을_넘으면_요약_호출_없이_중단한다() {
        // 첫 스텝은 요약이 없어 재압축 구제가 불가능하다 — 호출 전 검증만으로 중단해야 한다
        service = newService(10);
        givenChunks("가".repeat(30), "나".repeat(30));
        when(llmClient.summarize(eq(MODEL), anyString(), anyString())).thenReturn("요약12");
        when(llmClient.generateQuizCommandsFromMarkdown(any())).thenReturn(List.of(quiz()));

        assertThatThrownBy(() -> service.generate(MEMBER, FILE, MODEL))
                .isInstanceOf(IllegalStateException.class);
        verify(llmClient, never()).summarize(anyString(), anyString(), anyString());
        verify(llmClient, never()).generateQuizCommandsFromMarkdown(anyString());
    }

    @Test
    void 휴리스틱_토큰_추정은_한글을_2자당_1토큰으로_센다() {
        // "가나다라" 4자 → 2토큰, "abcd" 4자 → 1토큰
        assertThat(StackedQuizGenerationService.estimateTokens("가나다라")).isEqualTo(2);
        assertThat(StackedQuizGenerationService.estimateTokens("abcd")).isEqualTo(1);
    }
}
