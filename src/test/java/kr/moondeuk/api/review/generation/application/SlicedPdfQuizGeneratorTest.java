package kr.moondeuk.api.review.generation.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.task.SyncTaskExecutor;

import kr.moondeuk.api.content.domain.Content;
import kr.moondeuk.api.content.domain.FileType;
import kr.moondeuk.api.review.generation.application.dto.PdfSplitPreviewResult;
import kr.moondeuk.api.review.generation.infrastructure.ai.BedrockConcurrencyLimiter;
import kr.moondeuk.api.review.generation.infrastructure.ai.LlmClient;
import kr.moondeuk.api.review.generation.infrastructure.ai.QuizSourceDocument;
import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.pdf.PdfSliceArtifact;
import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.pdf.PdfSliceParams;
import kr.moondeuk.api.review.quiz.domain.QuizCommand;
import kr.moondeuk.api.review.quiz.exception.NoValidQuizException;
import kr.moondeuk.api.support.FakePdfSliceStore;
import kr.moondeuk.api.support.StackedSummaryPrompts;

class SlicedPdfQuizGeneratorTest {

    private static final Content PDF = Content.create("c1", "m", "deck.pdf", FileType.PDF, 1L, "https://s3/deck.pdf");

    private PdfSlicingService slicing;
    private LlmClient llmClient;
    private FakePdfSliceStore store;

    @BeforeEach
    void setUp() {
        slicing = mock(PdfSlicingService.class);
        llmClient = mock(LlmClient.class);
        store = new FakePdfSliceStore();
    }

    private SlicedPdfQuizGenerator generator(int budget) {
        return new SlicedPdfQuizGenerator(slicing, store, llmClient, StackedSummaryPrompts.realProvider(),
                new SyncTaskExecutor(), new BedrockConcurrencyLimiter(8),
                new GenerationModels("gen-model", "title-model"), budget, 4_718_592L, 100);
    }

    private static PdfSliceArtifact slice(int from, int to, String key) {
        return new PdfSliceArtifact("", from, to, 10L, key);
    }

    private static QuizCommand quiz(String q) {
        return new QuizCommand(q, "정답", List.of("정답", "오답1", "오답2", "오답3"));
    }

    @Test
    void 슬라이스가_하나면_원본을_통째로_v4_호출한다() {
        when(slicing.slice(eq("m"), eq(PDF), any()))
                .thenReturn(new PdfSplitPreviewResult("p", List.of(slice(1, 3, "k1"))));
        when(llmClient.generateQuizCommands(eq("gen-model"), eq(QuizSourceDocument.withoutImages("https://s3/deck.pdf")), eq("")))
                .thenReturn(List.of(quiz("q")));

        assertThat(generator(20).generate(PDF)).extracting(QuizCommand::question).containsExactly("q");
    }

    @Test
    void 슬라이스마다_문항_수_지시를_붙여_호출하고_슬라이스_순으로_합쳐_예산에서_절단한다() {
        when(slicing.slice(eq("m"), eq(PDF), any())).thenReturn(new PdfSplitPreviewResult("p",
                List.of(slice(1, 2, "k1"), slice(3, 4, "k2"), slice(5, 5, "k3"))));
        // 예산 5 / 슬라이스 3 → 슬라이스당 2
        when(llmClient.generateQuizCommands(eq("gen-model"), any(), eq(StackedSummaryPrompts.realProvider().countInstruction(2))))
                .thenAnswer(inv -> {
                    String url = ((QuizSourceDocument) inv.getArgument(1)).documentUrl();
                    return List.of(quiz(url + "-1"), quiz(url + "-2"));
                });

        List<QuizCommand> result = generator(5).generate(PDF);

        assertThat(result).hasSize(5);
        assertThat(result.get(0).question()).isEqualTo(store.urlOf("k1") + "-1");
        assertThat(result.get(4).question()).isEqualTo(store.urlOf("k3") + "-1");
    }

    @Test
    void 페이지_상한과_바이트_예산을_함께_넘긴다() {
        when(slicing.slice(eq("m"), eq(PDF), eq(PdfSliceParams.byteBudget(4_718_592L, 100))))
                .thenReturn(new PdfSplitPreviewResult("p", List.of(slice(1, 1, "k1"))));
        when(llmClient.generateQuizCommands(eq("gen-model"), any(), eq(""))).thenReturn(List.of(quiz("q")));

        assertThat(generator(20).generate(PDF)).hasSize(1);
    }

    @Test
    void 슬라이스_호출이_실패하면_CompletionException_이_아닌_원래_예외를_그대로_던진다() {
        when(slicing.slice(eq("m"), eq(PDF), any())).thenReturn(new PdfSplitPreviewResult("p",
                List.of(slice(1, 2, "k1"), slice(3, 4, "k2"), slice(5, 5, "k3"))));
        IllegalStateException failure = new IllegalStateException("슬라이스 호출 실패");
        when(llmClient.generateQuizCommands(eq("gen-model"), eq(QuizSourceDocument.withoutImages(store.urlOf("k1"))), any()))
                .thenReturn(List.of(quiz("q1")));
        when(llmClient.generateQuizCommands(eq("gen-model"), eq(QuizSourceDocument.withoutImages(store.urlOf("k2"))), any()))
                .thenThrow(failure);
        when(llmClient.generateQuizCommands(eq("gen-model"), eq(QuizSourceDocument.withoutImages(store.urlOf("k3"))), any()))
                .thenReturn(List.of(quiz("q3")));

        assertThatThrownBy(() -> generator(5).generate(PDF)).isSameAs(failure);
    }

    @Test
    void 한_슬라이스가_유효_문항_없음이면_나머지_슬라이스_결과만_합쳐진다() {
        // given — 표지·목차 슬라이스는 유효 문항 0개라 실 클라이언트가 NoValidQuizException 을 던진다(sanitize).
        // 그 슬라이스 하나로 파일 전체가 실패하면 안 된다 (DEV-422)
        when(slicing.slice(eq("m"), eq(PDF), any())).thenReturn(new PdfSplitPreviewResult("p",
                List.of(slice(1, 2, "k1"), slice(3, 4, "k2"), slice(5, 5, "k3"))));
        when(llmClient.generateQuizCommands(eq("gen-model"), eq(QuizSourceDocument.withoutImages(store.urlOf("k1"))), any()))
                .thenThrow(new NoValidQuizException());
        when(llmClient.generateQuizCommands(eq("gen-model"), eq(QuizSourceDocument.withoutImages(store.urlOf("k2"))), any()))
                .thenReturn(List.of(quiz("q2")));
        when(llmClient.generateQuizCommands(eq("gen-model"), eq(QuizSourceDocument.withoutImages(store.urlOf("k3"))), any()))
                .thenReturn(List.of(quiz("q3")));

        // when & then
        assertThat(generator(20).generate(PDF)).extracting(QuizCommand::question).containsExactly("q2", "q3");
    }

    @Test
    void 슬라이스가_계약보다_많이_만들면_슬라이스별로_절단해_뒤_슬라이스_몫을_남긴다() {
        // given — 예산 6 / 슬라이스 3 → 슬라이스당 2. 슬라이스 1이 5개를 만들어도 2개만 쓴다
        when(slicing.slice(eq("m"), eq(PDF), any())).thenReturn(new PdfSplitPreviewResult("p",
                List.of(slice(1, 2, "k1"), slice(3, 4, "k2"), slice(5, 5, "k3"))));
        when(llmClient.generateQuizCommands(eq("gen-model"), eq(QuizSourceDocument.withoutImages(store.urlOf("k1"))), any()))
                .thenReturn(List.of(quiz("a1"), quiz("a2"), quiz("a3"), quiz("a4"), quiz("a5")));
        when(llmClient.generateQuizCommands(eq("gen-model"), eq(QuizSourceDocument.withoutImages(store.urlOf("k2"))), any()))
                .thenReturn(List.of(quiz("b1"), quiz("b2")));
        when(llmClient.generateQuizCommands(eq("gen-model"), eq(QuizSourceDocument.withoutImages(store.urlOf("k3"))), any()))
                .thenReturn(List.of(quiz("c1"), quiz("c2")));

        // when
        List<QuizCommand> result = generator(6).generate(PDF);

        // then
        assertThat(result).extracting(QuizCommand::question)
                .containsExactly("a1", "a2", "b1", "b2", "c1", "c2");
    }

    @Test
    void 모든_슬라이스가_유효_문항_없음이면_유효_문항_없음_예외다() {
        when(slicing.slice(eq("m"), eq(PDF), any())).thenReturn(new PdfSplitPreviewResult("p",
                List.of(slice(1, 1, "k1"), slice(2, 2, "k2"))));
        when(llmClient.generateQuizCommands(eq("gen-model"), any(), any())).thenThrow(new NoValidQuizException());

        assertThatThrownBy(() -> generator(20).generate(PDF)).isInstanceOf(NoValidQuizException.class);
    }
}
