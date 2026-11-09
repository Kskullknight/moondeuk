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
import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.pdf.PdfSliceArtifact;
import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.pdf.PdfSliceParams;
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

    // 창을 넘기며 자르는 경로(DEV-702) — 창마다 콜백을 부르고 결과를 돌려준다
    @SuppressWarnings("unchecked")
    private void stubStreamedSlices(PdfSliceArtifact... slices) {
        when(slicing.slice(eq("m"), eq(PDF), eq(prepared), any(), any())).thenAnswer(invocation -> {
            java.util.function.Consumer<PdfSliceArtifact> onSlice = invocation.getArgument(4);
            for (PdfSliceArtifact slice : slices) {
                onSlice.accept(slice);
            }
            return new PdfSplitPreviewResult("p", List.of(slices));
        });
    }

    private static StagedOptions options(int pages, int overlap) {
        return StagedOptions.of(pages, overlap, null, null, null, null, null, null, null, null);
    }

    // 큐 경로(DEV-694) — 파일 준비 워커가 창만 잘라 S3 에 두고, 전사 워커가 창 하나씩 전사한다
    @Nested
    class 창_단위_호출 {

        @Test
        void 창을_자르는_대로_넘기고_준비_PDF_를_정리하며_창_수를_돌려준다() {
            // given
            stubStreamedSlices(slice(1, 5, "k1", 10L), slice(6, 9, "k2", 10L));
            List<String> received = new java.util.ArrayList<>();

            // when
            int count = stage.sliceWindows(PDF, options(5, 0), window -> received.add(window.s3Key()));

            // then
            assertThat(count).isEqualTo(2);
            assertThat(received).containsExactly("k1", "k2");
            org.mockito.Mockito.verify(prepared).close();
            assertThat(llmClient.transcribedUrls).isEmpty();
            // 창 예산은 주입값(setUp 의 100) — 상수 4.5MB 가 아니다
            verify(slicing).slice(eq("m"), eq(PDF), eq(prepared), eq(PdfSliceParams.fixedPages(5, 0, 100L)), any());
        }

        @Test
        void 창이_문서_한도를_넘으면_그_창을_넘기기_전에_실패한다() {
            // given — 한도 100 바이트, 둘째 창이 초과
            stubStreamedSlices(slice(1, 5, "k1", 10L), slice(6, 9, "k2", 101L));
            List<String> received = new java.util.ArrayList<>();

            // when & then
            assertThatThrownBy(() -> stage.sliceWindows(PDF, options(5, 0), window -> received.add(window.s3Key())))
                    .isInstanceOf(kr.moondeuk.api.review.generation.exception.PdfProcessingException.class);
            assertThat(received).containsExactly("k1");
        }

        @Test
        void 창_하나를_전사해_실제_쪽수_구분자를_단_본문을_돌려준다() {
            // given — 창 위치·쪽수만 있으면 된다(미리보기 텍스트·바이트 크기는 저장하지 않는다)
            PdfSliceArtifact window = new PdfSliceArtifact("", 6, 10, null, "k2");
            llmClient.transcripts.put(sliceStore.urlOf("k2"), "B");
            StagedPrompts custom = new StagedPrompts("sys", "페이지 {n}장", "cs", "c", "g", "gu", "fs", "f");

            // when
            TranscribeStage.WindowTranscript transcript = stage.transcribeWindow(window, custom, MODEL);

            // then
            assertThat(transcript.body()).isEqualTo("<<<PAGE 6>>>\nB");
            assertThat(transcript.durationMs()).isGreaterThanOrEqualTo(0);
            assertThat(llmClient.transcribeUserPrompts).containsExactly("페이지 5장");
            assertThat(llmClient.transcribeModelIds).containsExactly(MODEL);
        }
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
        void 창은_주입받은_바이트_예산으로_자른다() {
            // given — 예산이 상수(4.5MB)로 박혀 PDF_MAX_SLICE_BYTES 가 다운샘플 기준에 닿지 않던 문제(2026-11-05)
            stubSlices(slice(1, 5, "k1", 10L));

            // when
            stage.run(PDF, options(5, 1), prompts, MODEL);

            // then — setUp 의 maxSliceBytes=100
            verify(slicing).slice(eq("m"), eq(PDF), eq(prepared), eq(PdfSliceParams.fixedPages(5, 1, 100L)));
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

    // 쪽 누락 — 재전사하지 않는다(2026-11-02). 쪽별 재전사는 전사 단계 전체를 기다린 뒤 PDF 를 다시 잘라 돌려 잡을 1~2분 늦췄고,
    // 누락의 실제 원인이던 목차 점선 루프는 프롬프트로 막았다. 창 결과를 그대로 쓰고 항목 수만 기록한다
    @Nested
    class 쪽_누락 {

        @Test
        void 응답_항목이_보낸_쪽수보다_적어도_다시_전사하지_않고_창_결과를_쓴다() {
            // given — 1–3쪽 창은 2개만 돌려줬다, 4–6쪽 창은 정상
            stubSlices(slice(1, 3, "w1", 10L), slice(4, 6, "w2", 10L));
            llmClient.transcribedDocuments.put(sliceStore.urlOf("w1"), new TranscribedDocument(
                    List.of(new TranscribedPage(1, "표지"), new TranscribedPage(2, "본문")), 2));
            llmClient.transcribedDocuments.put(sliceStore.urlOf("w2"), new TranscribedDocument(
                    List.of(new TranscribedPage(1, "넷"), new TranscribedPage(2, "다섯"), new TranscribedPage(3, "여섯")), 3));

            // when
            StagedTranscription transcription = stage.run(PDF, options(3, 0), prompts, MODEL);

            // then — 창마다 한 번씩만 부르고, 응답 위치대로 쪽수를 단다
            assertThat(transcription.text()).isEqualTo("<<<PAGE 1>>>\n표지\n\n<<<PAGE 2>>>\n본문"
                    + "\n\n<<<PAGE 4>>>\n넷\n\n<<<PAGE 5>>>\n다섯\n\n<<<PAGE 6>>>\n여섯");
            assertThat(transcription.windows()).extracting(Window::returnedPages).containsExactly(2, 3);
            assertThat(transcription.calls()).hasSize(2);
            assertThat(llmClient.transcribedUrls).containsExactly(sliceStore.urlOf("w1"), sliceStore.urlOf("w2"));
            verify(slicing, times(1)).slice(eq("m"), eq(PDF), eq(prepared), any());
            verify(prepared).close();
        }
    }
}
