package kr.moondeuk.api.review.generation.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.task.SyncTaskExecutor;

import kr.moondeuk.api.content.domain.Content;
import kr.moondeuk.api.content.domain.FileType;
import kr.moondeuk.api.review.generation.application.dto.PdfSplitPreviewResult;
import kr.moondeuk.api.review.generation.exception.TranscriptionEmptyException;
import kr.moondeuk.api.review.generation.exception.PdfProcessingException;
import kr.moondeuk.api.review.generation.infrastructure.ai.LlmConcurrencyLimiter;
import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.chunk.Chunk;
import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.pdf.PdfSliceArtifact;
import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.pdf.PdfSliceParams;
import kr.moondeuk.api.review.generation.infrastructure.ai.transcribe.PdfTranscript;
import kr.moondeuk.api.review.generation.infrastructure.ai.transcribe.PdfTranscriptStore;
import kr.moondeuk.api.support.FakeLlmClient;
import kr.moondeuk.api.support.FakePdfSliceStore;
import kr.moondeuk.api.support.FakePdfTranscriptStore;
import kr.moondeuk.api.support.PdfTranscribePrompts;

class PdfTranscriptionServiceTest {

    private static final Content PDF = Content.create("c1", "m", "deck.pdf", FileType.PDF, 30L, "https://s3/deck.pdf");
    private static final String MODEL_ID = "test.transcribe-model";
    private static final long MAX_SLICE_BYTES = 1000L;

    private PdfSlicingService slicing;
    private FakePdfSliceStore sliceStore;
    private FakePdfTranscriptStore transcriptStore;
    private FakeLlmClient llmClient;

    @BeforeEach
    void setUp() {
        slicing = mock(PdfSlicingService.class);
        sliceStore = new FakePdfSliceStore();
        transcriptStore = new FakePdfTranscriptStore();
        llmClient = new FakeLlmClient();
    }

    private PdfTranscriptionService service(boolean cacheEnabled) {
        return service(cacheEnabled, transcriptStore);
    }

    private PdfTranscriptionService service(boolean cacheEnabled, PdfTranscriptStore store) {
        return service(cacheEnabled, store, 2);
    }

    private PdfTranscriptionService service(boolean cacheEnabled, PdfTranscriptStore store, int pagesPerChunk) {
        return new PdfTranscriptionService(slicing, sliceStore, store, llmClient,
                PdfTranscribePrompts.realProvider(), new SyncTaskExecutor(), new LlmConcurrencyLimiter(8),
                pagesPerChunk, 1, MODEL_ID, 8192, cacheEnabled, MAX_SLICE_BYTES);
    }

    private static PdfSliceArtifact slice(int from, int to, String key) {
        return new PdfSliceArtifact("", from, to, 10L, key);
    }

    private static PdfSliceArtifact slice(int from, int to, String key, long byteSize) {
        return new PdfSliceArtifact("", from, to, byteSize, key);
    }

    private void stubSlices(PdfSliceArtifact... slices) {
        when(slicing.slice(eq("m"), eq(PDF), any())).thenReturn(new PdfSplitPreviewResult("p", List.of(slices)));
    }

    @Test
    void 창은_주입받은_바이트_예산으로_자른다() {
        // given
        stubSlices(slice(1, 2, "k1"));
        llmClient.transcripts.put(sliceStore.urlOf("k1"), "A");

        // when
        service(false).transcribe(PDF);

        // then — 창 2·겹침 1, 예산은 상수(4.5MB)가 아니라 주입값
        verify(slicing).slice(eq("m"), eq(PDF), eq(PdfSliceParams.fixedPages(2, 1, MAX_SLICE_BYTES)));
    }

    @Test
    void 슬라이스마다_텍스트로_변환해_창_순서대로_청크를_만들고_두_번째_창부터_첫_페이지_제외_지시를_보낸다() {
        // given
        stubSlices(slice(1, 2, "k1"), slice(2, 3, "k2"), slice(3, 4, "k3"));
        llmClient.transcripts.put(sliceStore.urlOf("k1"), "1페이지 본문");
        llmClient.transcripts.put(sliceStore.urlOf("k2"), "2페이지 본문");
        llmClient.transcripts.put(sliceStore.urlOf("k3"), "3페이지 본문");

        // when
        List<Chunk> chunks = service(true).transcribe(PDF);

        // then
        assertThat(chunks).extracting(Chunk::getText)
                .containsExactly("1페이지 본문", "2페이지 본문", "3페이지 본문");
        assertThat(llmClient.transcribedUrls)
                .containsExactly(sliceStore.urlOf("k1"), sliceStore.urlOf("k2"), sliceStore.urlOf("k3"));
        assertThat(llmClient.transcribeUserPrompts.get(0)).doesNotContain("전사하지");
        assertThat(llmClient.transcribeUserPrompts.get(1)).contains("전사하지");
        assertThat(llmClient.transcribeUserPrompts.get(2)).contains("전사하지");
    }

    // 창별 전사 대상 페이지 수 n(DEV-597) — 첨부 페이지 수에서 겹침 창의 문맥용 첫 장을 뺀 값을 프롬프트에 "최대 n개"로 알린다
    @Test
    void 창마다_겹침과_마지막_창_길이를_반영한_전사_대상_페이지_수를_프롬프트에_싣는다() {
        // given — 12페이지, 창 5장·겹침 1장: 1-5 / 5-9 / 9-12
        stubSlices(slice(1, 5, "k1"), slice(5, 9, "k2"), slice(9, 12, "k3"));

        // when
        service(false, transcriptStore, 5).transcribe(PDF);

        // then
        assertThat(llmClient.transcribeUserPrompts.get(0)).contains("5장").contains("최대 5개");
        assertThat(llmClient.transcribeUserPrompts.get(1)).contains("4장").contains("최대 4개");
        assertThat(llmClient.transcribeUserPrompts.get(2)).contains("3장").contains("최대 3개");
    }

    @Test
    void 한_페이지짜리_PDF는_전사_대상이_1장이다() {
        // given
        stubSlices(slice(1, 1, "k1"));

        // when
        service(false, transcriptStore, 5).transcribe(PDF);

        // then
        assertThat(llmClient.transcribeUserPrompts).singleElement()
                .satisfies(prompt -> assertThat(prompt).contains("1장").contains("최대 1개").doesNotContain("전사하지"));
    }

    @Test
    void 마지막_겹침_창에_새_페이지가_한_장뿐이면_전사_대상이_1장이다() {
        // given — 10페이지: 1-5 / 5-9 / 9-10, 마지막 창은 문맥용 9쪽을 빼면 10쪽 한 장
        stubSlices(slice(1, 5, "k1"), slice(5, 9, "k2"), slice(9, 10, "k3"));

        // when
        service(false, transcriptStore, 5).transcribe(PDF);

        // then
        assertThat(llmClient.transcribeUserPrompts.get(2)).contains("전사하지").contains("1장").contains("최대 1개");
    }

    @Test
    void 모델이_전사_대상보다_적은_페이지를_돌려줘도_받은_내용으로_청크를_만든다() {
        // given — 5장 창인데 전사 텍스트는 한 페이지 분량
        stubSlices(slice(1, 5, "k1"));
        llmClient.transcripts.put(sliceStore.urlOf("k1"), "<<<PAGE>>>\n1페이지 본문");

        // when
        List<Chunk> chunks = service(false, transcriptStore, 5).transcribe(PDF);

        // then
        assertThat(chunks).extracting(Chunk::getText).containsExactly("<<<PAGE>>>\n1페이지 본문");
    }

    @Test
    void 빈_텍스트_변환은_건너뛰고_전부_비면_전사_결과_없음_예외다() {
        // given — 표지처럼 텍스트가 없는 슬라이스는 건너뛰고, 나머지가 살아있으면 그 청크만 남는다
        stubSlices(slice(1, 2, "k1"), slice(2, 3, "k2"));
        llmClient.transcripts.put(sliceStore.urlOf("k1"), "   ");
        llmClient.transcripts.put(sliceStore.urlOf("k2"), "본문 있음");

        assertThat(service(true).transcribe(PDF)).extracting(Chunk::getText).containsExactly("본문 있음");

        // given — 전부 비면 전사 결과 없음 예외(TRANSCRIPTION_EMPTY, DEV-598)
        transcriptStore = new FakePdfTranscriptStore();
        llmClient.transcripts.put(sliceStore.urlOf("k1"), "");
        llmClient.transcripts.put(sliceStore.urlOf("k2"), "   ");

        assertThatThrownBy(() -> service(true).transcribe(PDF)).isInstanceOf(TranscriptionEmptyException.class);
    }

    @Test
    void 캐시가_있으면_슬라이스와_텍스트_변환을_호출하지_않는다() {
        // given
        transcriptStore.save("m", "c1", "v2-p2-o1-test.transcribe-model-30",
                new PdfTranscript(MODEL_ID, 2, 1, List.of(new PdfTranscript.Page(1, 2, "캐시된 본문"))));

        // when
        List<Chunk> chunks = service(true).transcribe(PDF);

        // then
        assertThat(chunks).extracting(Chunk::getText).containsExactly("캐시된 본문");
        verifyNoInteractions(slicing);
        assertThat(llmClient.transcribedUrls).isEmpty();
    }

    @Test
    void 캐시_미스면_텍스트_변환_후_저장한다() {
        // given
        stubSlices(slice(1, 2, "k1"), slice(2, 3, "k2"));
        llmClient.transcripts.put(sliceStore.urlOf("k1"), "1페이지 본문");
        llmClient.transcripts.put(sliceStore.urlOf("k2"), "2페이지 본문");

        // when
        service(true).transcribe(PDF);

        // then
        assertThat(transcriptStore.saveCount).isEqualTo(1);
        PdfTranscript saved = transcriptStore.load("m", "c1", "v2-p2-o1-test.transcribe-model-30").orElseThrow();
        assertThat(saved.pages()).extracting(PdfTranscript.Page::pageStart, PdfTranscript.Page::pageEnd)
                .containsExactly(tuple(1, 2), tuple(2, 3));
    }

    @Test
    void 모델을_지정하면_그_모델로_변환하고_캐시도_모델별_프로필로_따로_남긴다() {
        // given — 워크벤치가 실행 단위로 텍스트 변환 모델을 바꿔 비교한다. 기본 모델 캐시와 섞이면 안 된다
        stubSlices(slice(1, 2, "k1"));

        // when
        service(true).transcribe(PDF, "other.model:0");

        // then
        assertThat(llmClient.transcribeModelIds).containsExactly("other.model:0");
        assertThat(transcriptStore.load("m", "c1", "v2-p2-o1-other.model_0-30")).isPresent();
        assertThat(transcriptStore.load("m", "c1", "v2-p2-o1-test.transcribe-model-30")).isEmpty();
        assertThat(transcriptStore.load("m", "c1", "v2-p2-o1-other.model_0-30").orElseThrow().modelId())
                .isEqualTo("other.model:0");
    }

    @Test
    void 캐시_비활성화면_텍스트_변환_후_저장하지_않는다() {
        // given
        stubSlices(slice(1, 2, "k1"), slice(2, 3, "k2"));
        llmClient.transcripts.put(sliceStore.urlOf("k1"), "1페이지 본문");
        llmClient.transcripts.put(sliceStore.urlOf("k2"), "2페이지 본문");

        // when
        service(false).transcribe(PDF);

        // then
        assertThat(transcriptStore.saveCount).isEqualTo(0);
    }

    @Test
    void 한_슬라이스_텍스트_변환이_실패하면_원래_예외를_던진다() {
        // given
        stubSlices(slice(1, 2, "k1"), slice(2, 3, "k2"));
        RuntimeException failure = new IllegalStateException("텍스트 변환 실패");
        llmClient.error = failure;

        // when & then
        assertThatThrownBy(() -> service(true).transcribe(PDF)).isSameAs(failure);
    }

    @Test
    void 슬라이스가_바이트_상한을_넘으면_텍스트_변환_없이_즉시_실패한다() {
        // given — 스캔 PDF 흉내: 한 창이 maxSliceBytes(1000)를 넘는다(I1)
        stubSlices(slice(1, 2, "k1", MAX_SLICE_BYTES + 1), slice(2, 3, "k2"));

        // when & then
        assertThatThrownBy(() -> service(true).transcribe(PDF))
                .isInstanceOf(PdfProcessingException.class)
                .hasMessageContaining("pages=1-2")
                .hasMessageContaining("limit=" + MAX_SLICE_BYTES);
        assertThat(llmClient.transcribedUrls).isEmpty();
    }

    @Test
    void 캐시_조회가_실패해도_미스로_취급해_텍스트_변환을_진행한다() {
        // given — S3 조회 예외를 흉내낸다(I2)
        PdfTranscriptStore flaky = mock(PdfTranscriptStore.class);
        when(flaky.load(any(), any(), any())).thenThrow(new RuntimeException("S3 조회 실패"));
        stubSlices(slice(1, 2, "k1"), slice(2, 3, "k2"));
        llmClient.transcripts.put(sliceStore.urlOf("k1"), "1페이지 본문");
        llmClient.transcripts.put(sliceStore.urlOf("k2"), "2페이지 본문");

        // when
        List<Chunk> chunks = service(true, flaky).transcribe(PDF);

        // then — 텍스트 변환이 정상 진행되어 결과가 나온다(캐시 조회 실패는 미스로 처리)
        assertThat(chunks).extracting(Chunk::getText).containsExactly("1페이지 본문", "2페이지 본문");
    }

    @Test
    void 캐시_저장이_실패해도_결과는_반환된다() {
        // given — S3 저장 예외를 흉내낸다(I2)
        PdfTranscriptStore flaky = mock(PdfTranscriptStore.class);
        when(flaky.load(any(), any(), any())).thenReturn(Optional.empty());
        org.mockito.Mockito.doThrow(new RuntimeException("S3 저장 실패"))
                .when(flaky).save(any(), any(), any(), any());
        stubSlices(slice(1, 2, "k1"), slice(2, 3, "k2"));
        llmClient.transcripts.put(sliceStore.urlOf("k1"), "1페이지 본문");
        llmClient.transcripts.put(sliceStore.urlOf("k2"), "2페이지 본문");

        // when
        List<Chunk> chunks = service(true, flaky).transcribe(PDF);

        // then — 저장 실패를 무시하고 텍스트 변환 결과를 그대로 반환한다
        assertThat(chunks).extracting(Chunk::getText).containsExactly("1페이지 본문", "2페이지 본문");
    }

    @Test
    void overlap_pages가_1을_넘으면_기동_실패한다() {
        // given — 프롬프트가 첫 페이지 1장만 제외를 지시하므로 2 이상은 중복 변환(I4)
        assertThatThrownBy(() -> new PdfTranscriptionService(slicing, sliceStore, transcriptStore, llmClient,
                PdfTranscribePrompts.realProvider(), new SyncTaskExecutor(), new LlmConcurrencyLimiter(8),
                5, 2, MODEL_ID, 8192, true, MAX_SLICE_BYTES))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("overlap-pages");
    }
}
