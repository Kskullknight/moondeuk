package kr.moondeuk.api.review.generation.application.staged;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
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
import kr.moondeuk.api.review.generation.infrastructure.ai.LlmResponseParser.TranscribedDocument;
import kr.moondeuk.api.review.generation.infrastructure.ai.LlmResponseParser.TranscribedPage;
import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.pdf.PdfSliceParams;
import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.pdf.PdfSliceArtifact;
import kr.moondeuk.api.review.generation.domain.staged.StagedTranscription;
import kr.moondeuk.api.review.generation.domain.staged.StagedTranscription.Window;
import kr.moondeuk.api.support.FakeLlmClient;
import kr.moondeuk.api.support.FakePdfSliceStore;
import kr.moondeuk.api.support.StagedPromptsSupport;

// 단계 파이프라인 전사 — 창 슬라이싱 후 요청 프롬프트로 병렬 전사해 전사본 1개로 병합. 캐시 없음(TranscriptStore 의존 자체가 없다).
class TranscribeStageTest {

    private static final Content PDF = Content.create("c1", "m", "deck.pdf", FileType.PDF, 30L, "https://s3/deck.pdf");
    private static final String MODEL = "test.transcribe-model";

    private PdfSlicingService slicing;
    private PdfSlicingService.PreparedPdf prepared;
    private FakePdfSliceStore sliceStore;
    private FakeLlmClient llmClient;
    private TranscribeStage stage;
    private StagedPrompts prompts;

    @BeforeEach
    void setUp() {
        slicing = mock(PdfSlicingService.class);
        prepared = mock(PdfSlicingService.PreparedPdf.class);
        when(slicing.prepare(PDF)).thenReturn(prepared);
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
        when(slicing.slice(eq("m"), eq(PDF), eq(prepared), any())).thenReturn(new PdfSplitPreviewResult("p", List.of(slices)));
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
            StagedTranscription transcription = stage.run(PDF, options(5, 1), prompts, MODEL);

            // then
            // 쪽수 구분자 — 둘째 창(5–9)은 겹친 5쪽을 빼고 받으라고 지시하므로 첫 페이지가 6쪽
            String expected = "<<<PAGE 1>>>\nA\n\n<<<PAGE 6>>>\nB";
            assertThat(transcription.text()).isEqualTo(expected);
            assertThat(transcription.chars()).isEqualTo(expected.length());
            assertThat(transcription.windows())
                    .extracting(Window::pageStart, Window::pageEnd, Window::chars, Window::blank)
                    .containsExactly(tuple(1, 5, "<<<PAGE 1>>>\nA".length(), false), tuple(5, 9, "<<<PAGE 6>>>\nB".length(), false));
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

    // 진행률 신호(DEV-655) — 창을 자르면 창 수를, 창 전사가 끝날 때마다 완료를 알린다
    @Nested
    class 진행률 {

        @Test
        void 창을_자른_뒤_창_수를_알리고_창마다_전사_완료를_알린다() {
            // given
            stubSlices(slice(1, 5, "k1", 10L), slice(6, 10, "k2", 10L));
            List<Integer> reported = new ArrayList<>();

            // when
            stage.run(PDF, options(5, 0), prompts, MODEL, new StagedProgress(reported::add));

            // then — 5 → 5 + 40×1/2 → 45
            assertThat(reported).containsExactly(5, 25, 45);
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
            StagedTranscription transcription = stage.run(PDF, options(5, 1), prompts, MODEL);

            // then
            assertThat(transcription.text()).isEqualTo("<<<PAGE 1>>>\nA");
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

    @Nested
    class 쪽수 {

        @Test
        void 응답_위치에_창_시작_페이지를_더하고_빠진_페이지만큼_건너뛴다() {
            // given — 11–15쪽 창, 응답 2번째(12쪽)가 판독 불가로 빠졌다
            List<TranscribedPage> pages = List.of(new TranscribedPage(1, "가"), new TranscribedPage(3, "다"));

            // when
            String text = TranscribeStage.numbered(pages, slice(11, 15, "k", 10L), false, 5);

            // then
            assertThat(text).isEqualTo("<<<PAGE 11>>>\n가\n\n<<<PAGE 13>>>\n다");
        }

        @Test
        void 겹침_창에서_모델이_겹친_첫_장까지_적었으면_보정하지_않는다() {
            // given — 5–9쪽 창, 4장만 받으라 했는데 5장을 적었다
            List<TranscribedPage> pages = List.of(new TranscribedPage(1, "5쪽"), new TranscribedPage(5, "9쪽"));

            // when
            String text = TranscribeStage.numbered(pages, slice(5, 9, "k", 10L), true, 4);

            // then
            assertThat(text).isEqualTo("<<<PAGE 5>>>\n5쪽\n\n<<<PAGE 9>>>\n9쪽");
        }
    }

    @Nested
    class 쪽_누락_재전사 {

        @Test
        void 응답_항목이_보낸_쪽수보다_적은_창만_한_쪽씩_다시_전사한다() {
            // given — 1–3쪽 창은 2쪽을 통째로 건너뛰고 2개만 돌려줬다(1·3쪽 내용을 1·2쪽으로 적음), 4–6쪽 창은 정상
            when(slicing.slice(eq("m"), eq(PDF), eq(prepared), eq(PdfSliceParams.fixedPages(3, 0))))
                    .thenReturn(new PdfSplitPreviewResult("p", List.of(slice(1, 3, "w1", 10L), slice(4, 6, "w2", 10L))));
            when(slicing.slice(eq("m"), eq(PDF), eq(prepared), eq(PdfSliceParams.fixedPages(1, 0))))
                    .thenReturn(new PdfSplitPreviewResult("p1", List.of(slice(1, 1, "s1", 1L), slice(2, 2, "s2", 1L),
                            slice(3, 3, "s3", 1L), slice(4, 4, "s4", 1L), slice(5, 5, "s5", 1L), slice(6, 6, "s6", 1L))));
            llmClient.transcribedDocuments.put(sliceStore.urlOf("w1"), new TranscribedDocument(
                    List.of(new TranscribedPage(1, "표지"), new TranscribedPage(2, "본문")), 2));
            llmClient.transcribedDocuments.put(sliceStore.urlOf("w2"), new TranscribedDocument(
                    List.of(new TranscribedPage(1, "넷"), new TranscribedPage(2, "다섯"), new TranscribedPage(3, "여섯")), 3));
            llmClient.transcribedDocuments.put(sliceStore.urlOf("s1"), new TranscribedDocument(
                    List.of(new TranscribedPage(1, "표지")), 1));
            llmClient.transcribedDocuments.put(sliceStore.urlOf("s2"), new TranscribedDocument(
                    List.of(new TranscribedPage(1, "목차")), 1));
            llmClient.transcribedDocuments.put(sliceStore.urlOf("s3"), new TranscribedDocument(
                    List.of(new TranscribedPage(1, "본문")), 1));

            // when
            StagedTranscription transcription = stage.run(PDF, options(3, 0), prompts, MODEL);

            // then — 1–3쪽은 쪽별 결과로, 4–6쪽은 창 결과 그대로
            assertThat(transcription.text()).isEqualTo("<<<PAGE 1>>>\n표지\n\n<<<PAGE 2>>>\n목차\n\n<<<PAGE 3>>>\n본문"
                    + "\n\n<<<PAGE 4>>>\n넷\n\n<<<PAGE 5>>>\n다섯\n\n<<<PAGE 6>>>\n여섯");
            assertThat(transcription.windows()).extracting(Window::returnedPages, Window::perPage)
                    .containsExactly(tuple(2, true), tuple(3, false));
            assertThat(transcription.calls()).hasSize(5);
            assertThat(llmClient.transcribedUrls).doesNotContain(sliceStore.urlOf("s4"));
            // 쪽별 재전사도 처음 준비한 PDF 를 다시 쓴다 — docx 면 LibreOffice 렌더·다운로드가 한 번뿐이고, 끝나면 정리한다
            verify(slicing, times(1)).prepare(PDF);
            verify(prepared).close();
        }

        @Test
        void 항목_수를_모르면_다시_전사하지_않는다() {
            // given — 기본 구현(항목 수 -1)
            stubSlices(slice(1, 5, "k1", 10L));
            llmClient.transcripts.put(sliceStore.urlOf("k1"), "A");

            // when
            StagedTranscription transcription = stage.run(PDF, options(5, 0), prompts, MODEL);

            // then
            assertThat(transcription.windows().get(0).perPage()).isFalse();
            assertThat(transcription.calls()).hasSize(1);
        }
    }
}
