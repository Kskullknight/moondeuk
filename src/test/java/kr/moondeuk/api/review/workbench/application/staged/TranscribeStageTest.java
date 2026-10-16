package kr.moondeuk.api.review.workbench.application.staged;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.core.task.SyncTaskExecutor;

import kr.moondeuk.api.content.domain.Content;
import kr.moondeuk.api.content.domain.FileType;
import kr.moondeuk.api.review.generation.application.PdfSlicingService;
import kr.moondeuk.api.review.generation.application.dto.LlmCallRecord;
import kr.moondeuk.api.review.generation.application.dto.PdfSplitPreviewResult;
import kr.moondeuk.api.review.generation.exception.PdfProcessingException;
import kr.moondeuk.api.review.generation.exception.TranscriptionEmptyException;
import kr.moondeuk.api.review.generation.infrastructure.ai.LlmConcurrencyLimiter;
import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.pdf.PdfSliceArtifact;
import kr.moondeuk.api.review.workbench.domain.staged.StagedRun.Transcription;
import kr.moondeuk.api.review.workbench.domain.staged.StagedRun.Window;
import kr.moondeuk.api.support.FakeLlmClient;
import kr.moondeuk.api.support.FakePdfSliceStore;
import kr.moondeuk.api.support.StagedPromptsSupport;

// 단계 파이프라인 전사 — 창 슬라이싱 후 요청 프롬프트로 병렬 전사해 전사본 1개로 병합. 캐시 없음(TranscriptStore 의존 자체가 없다).
class TranscribeStageTest {

    private static final Content PDF = Content.create("c1", "m", "deck.pdf", FileType.PDF, 30L, "https://s3/deck.pdf");
    private static final String MODEL = "test.transcribe-model";

    private PdfSlicingService slicing;
    private FakePdfSliceStore sliceStore;
    private FakeLlmClient llmClient;
    private TranscribeStage stage;
    private StagedPrompts prompts;

    @BeforeEach
    void setUp() {
        slicing = mock(PdfSlicingService.class);
        sliceStore = new FakePdfSliceStore();
        llmClient = new FakeLlmClient();
        stage = new TranscribeStage(slicing, sliceStore, llmClient, new SyncTaskExecutor(),
                new LlmConcurrencyLimiter(8), 8192, 100L);
        prompts = StagedPromptsSupport.realDefaults().defaults();
    }

    private static PdfSliceArtifact slice(int from, int to, String key, long bytes) {
        return new PdfSliceArtifact("", from, to, bytes, key);
    }

    private void stubSlices(PdfSliceArtifact... slices) {
        when(slicing.slice(eq("m"), eq(PDF), any())).thenReturn(new PdfSplitPreviewResult("p", List.of(slices)));
    }

    private static StagedOptions options(int pages, int overlap) {
        return StagedOptions.of(pages, overlap, null, null, null, null, null, null, null, null);
    }

    @Nested
    class 창_전사 {

        @Test
        void 창마다_병렬_전사해_빈_줄로_이어_전사본_하나를_만든다() {
            // given — 9쪽, 창 5·겹침 1: 1-5 / 5-9
            stubSlices(slice(1, 5, "k1", 10L), slice(5, 9, "k2", 10L));
            llmClient.transcripts.put(sliceStore.urlOf("k1"), "A");
            llmClient.transcripts.put(sliceStore.urlOf("k2"), "B");

            // when
            Transcription transcription = stage.run(PDF, options(5, 1), prompts, MODEL);

            // then
            assertThat(transcription.text()).isEqualTo("A\n\nB");
            assertThat(transcription.chars()).isEqualTo("A\n\nB".length());
            assertThat(transcription.windows())
                    .extracting(Window::pageStart, Window::pageEnd, Window::chars, Window::blank)
                    .containsExactly(tuple(1, 5, 1, false), tuple(5, 9, 1, false));
            assertThat(llmClient.transcribedUrls).containsExactly(sliceStore.urlOf("k1"), sliceStore.urlOf("k2"));
            assertThat(llmClient.transcribeModelIds).containsOnly(MODEL);
            assertThat(transcription.calls()).extracting(LlmCallRecord::kind, LlmCallRecord::segment,
                    LlmCallRecord::modelId).containsExactly(tuple("transcribe", 1, MODEL), tuple("transcribe", 2, MODEL));
        }

        @Test
        void 두_번째_창부터_겹친_첫_장을_뺀_페이지_수를_프롬프트에_넣는다() {
            // given — 요청 프롬프트에 {n} 자리표시자
            stubSlices(slice(1, 5, "k1", 10L), slice(5, 9, "k2", 10L));
            StagedPrompts custom = new StagedPrompts("sys", "페이지 {n}장", "cs", "c", "g", "gu", "fs", "f");

            // when
            stage.run(PDF, options(5, 1), custom, MODEL);

            // then
            assertThat(llmClient.transcribeUserPrompts).containsExactly("페이지 5장", "페이지 4장");
        }

        @Test
        void 겹침이_없으면_모든_창이_전체_페이지_수를_받는다() {
            // given — 겹침 0: 1-5 / 6-10
            stubSlices(slice(1, 5, "k1", 10L), slice(6, 10, "k2", 10L));
            StagedPrompts custom = new StagedPrompts("sys", "페이지 {n}장", "cs", "c", "g", "gu", "fs", "f");

            // when
            stage.run(PDF, options(5, 0), custom, MODEL);

            // then
            assertThat(llmClient.transcribeUserPrompts).containsExactly("페이지 5장", "페이지 5장");
        }
    }

    @Nested
    class 빈_창과_상한 {

        @Test
        void 빈_창은_제외하고_blank_로_기록한다() {
            // given
            stubSlices(slice(1, 5, "k1", 10L), slice(5, 9, "k2", 10L));
            llmClient.transcripts.put(sliceStore.urlOf("k1"), "A");
            llmClient.transcripts.put(sliceStore.urlOf("k2"), "  ");

            // when
            Transcription transcription = stage.run(PDF, options(5, 1), prompts, MODEL);

            // then
            assertThat(transcription.text()).isEqualTo("A");
            assertThat(transcription.windows()).hasSize(2);
            assertThat(transcription.windows().get(1).blank()).isTrue();
            assertThat(transcription.windows().get(1).chars()).isZero();
        }

        @Test
        void 모든_창이_비면_TranscriptionEmptyException() {
            // given
            stubSlices(slice(1, 5, "k1", 10L), slice(5, 9, "k2", 10L));
            llmClient.transcripts.put(sliceStore.urlOf("k1"), "");
            llmClient.transcripts.put(sliceStore.urlOf("k2"), "   ");

            // when & then
            assertThatThrownBy(() -> stage.run(PDF, options(5, 1), prompts, MODEL))
                    .isInstanceOf(TranscriptionEmptyException.class);
        }

        @Test
        void 창_바이트가_상한을_넘으면_LLM_호출_없이_PdfProcessingException() {
            // given — 상한 100 바이트
            stubSlices(slice(1, 5, "k1", 10L), slice(5, 9, "k2", 101L));

            // when & then
            assertThatThrownBy(() -> stage.run(PDF, options(5, 1), prompts, MODEL))
                    .isInstanceOf(PdfProcessingException.class)
                    .hasMessageContaining("pages=5-9");
            assertThat(llmClient.transcribedUrls).isEmpty();
        }
    }
}
