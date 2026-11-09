package kr.moondeuk.api.review.generation.application.staged;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.function.Consumer;
import java.util.stream.Collectors;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.task.TaskExecutor;
import org.springframework.stereotype.Component;

import kr.moondeuk.api.content.domain.Content;
import kr.moondeuk.api.review.generation.application.PdfSlicingService;
import kr.moondeuk.api.review.generation.application.dto.LlmCallRecord;
import kr.moondeuk.api.review.generation.domain.TokenEstimator;
import kr.moondeuk.api.review.generation.exception.PdfProcessingException;
import kr.moondeuk.api.review.generation.exception.TranscriptionEmptyException;
import kr.moondeuk.api.review.generation.infrastructure.ai.LlmClient;
import kr.moondeuk.api.review.generation.infrastructure.ai.LlmConcurrencyLimiter;
import kr.moondeuk.api.review.generation.infrastructure.ai.LlmResponseParser.TranscribedDocument;
import kr.moondeuk.api.review.generation.infrastructure.ai.LlmResponseParser.TranscribedPage;
import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.pdf.PdfSliceArtifact;
import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.pdf.PdfSliceParams;
import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.pdf.PdfSliceStore;
import kr.moondeuk.api.review.generation.domain.sentence.FragmentSplitter;
import kr.moondeuk.api.review.generation.domain.staged.StagedTranscription;
import kr.moondeuk.api.review.generation.domain.staged.StagedTranscription.Window;
import lombok.extern.slf4j.Slf4j;

// 단계 파이프라인 전사 — PDF 를 요청 창 크기·겹침으로 슬라이싱해 창마다 요청 프롬프트(시스템·사용자)로 병렬 전사하고, 비지 않은
// 창 텍스트를 빈 줄로 이어 전사본 1개를 만든다. 페이지마다 실제 쪽수 구분자(<<<PAGE n>>>, n = 창 시작 페이지 + 응답 위치 − 1)를
// 붙여 문장 청킹·근거 문장 위치 찾기까지 쪽수가 따라가게 한다(운영 전사본의 번호 없는 구분자와 다름). 운영 PdfTranscriptionService 와 달리 캐시 조회·저장이 없다(프롬프트·창·모델을
// 바꿔 가며 비교하는 실험이라 항상 재전사). 창 바이트가 문서 한도를 넘으면 LLM 호출 전에 실패시킨다(fixedPages 는 관대 정책).
@Slf4j
@Component
public class TranscribeStage {

    static final String KIND = "transcribe";

    private final PdfSlicingService slicingService;
    private final PdfSliceStore sliceStore;
    private final LlmClient llmClient;
    private final TaskExecutor executor;
    private final LlmConcurrencyLimiter limiter;
    private final int maxOutputTokens;
    private final long maxSliceBytes;

    public TranscribeStage(PdfSlicingService slicingService,
                           PdfSliceStore sliceStore,
                           LlmClient llmClient,
                           @Qualifier("virtualTaskExecutor") TaskExecutor executor,
                           LlmConcurrencyLimiter limiter,
                           @Value("${app.review.generation.pdf.transcribe.max-output-tokens}") int maxOutputTokens,
                           @Value("${app.review.split.pdf-max-slice-bytes}") long maxSliceBytes) {
        this.slicingService = slicingService;
        this.sliceStore = sliceStore;
        this.llmClient = llmClient;
        this.executor = executor;
        this.limiter = limiter;
        this.maxOutputTokens = maxOutputTokens;
        this.maxSliceBytes = maxSliceBytes;
    }

    public StagedTranscription run(Content content, StagedOptions options, StagedPrompts prompts, String modelId) {
        return run(content, options, prompts, modelId, StagedProgress.NONE);
    }

    // 진행률(DEV-655) — 창을 자르면 창 수를, 창 전사가 끝날 때마다 완료를 알린다
    public StagedTranscription run(Content content, StagedOptions options, StagedPrompts prompts, String modelId,
                                   StagedProgress progress) {
        long start = System.nanoTime();
        // 준비 PDF(docx 렌더·다운로드·회전 판정)를 창 자르기에 쓰고 끝나면 정리한다
        try (PdfSlicingService.PreparedPdf prepared = slicingService.prepare(content)) {
            return run(content, prepared, options, prompts, modelId, start, progress);
        }
    }

    // 큐 경로(DEV-694) ⓪ — 창만 잘라 S3 에 둔다(전사는 창마다 따로). 창을 자르는 대로 onWindow 로 넘기고(DEV-702 — 마지막 창을
    // 자르기 전에 앞 창부터 전사), 창 수를 돌려준다. 문서 한도를 넘는 창은 넘기기 전에 실패시킨다 — 그 앞 창은 이미 넘어갔다
    public int sliceWindows(Content content, StagedOptions options, Consumer<PdfSliceArtifact> onWindow) {
        try (PdfSlicingService.PreparedPdf prepared = slicingService.prepare(content)) {
            return slicingService.slice(content.getMemberId(), content, prepared,
                    PdfSliceParams.fixedPages(options.pagesPerWindow(), options.overlapPages(), maxSliceBytes),
                    slice -> {
                        checkSliceSizes(List.of(slice));
                        onWindow.accept(slice);
                    }).slices().size();
        }
    }

    // 큐 경로(DEV-694) ① — 창 하나를 전사해 실제 쪽수 구분자를 단 본문을 돌려준다. 겹침 없는 창(운영 STAGED 기본)만 —
    // 창 위치(pageStart~pageEnd)와 S3 키만 있으면 된다. LLM 리미터는 여기서 잡는다(리프 호출)
    public WindowTranscript transcribeWindow(PdfSliceArtifact window, StagedPrompts prompts, String modelId) {
        int pages = pagesToTranscribe(window, false);
        String userPrompt = PromptText.render(prompts.transcribeUser(), Map.of("n", String.valueOf(pages)));
        WindowCall call = limiter.run(() -> transcribeWindow(0, window, false, pages, prompts.transcribeSystem(),
                userPrompt, modelId));
        if (call.skippedPages()) {
            log.warn("전사 창 쪽 누락 — 재전사 없이 창 결과 사용 [pages={}-{}, sent={}, returned={}]", window.pageStart(),
                    window.pageEnd(), pages, call.entries());
        }
        return new WindowTranscript(call.body(), call.durationMs());
    }

    public record WindowTranscript(String body, long durationMs) {
    }

    private StagedTranscription run(Content content, PdfSlicingService.PreparedPdf prepared, StagedOptions options,
                                    StagedPrompts prompts, String modelId, long start, StagedProgress progress) {
        List<PdfSliceArtifact> slices = slicingService.slice(content.getMemberId(), content, prepared,
                PdfSliceParams.fixedPages(options.pagesPerWindow(), options.overlapPages(), maxSliceBytes)).slices();
        checkSliceSizes(slices);
        progress.windowsSliced(slices.size());

        List<CompletableFuture<WindowCall>> futures = new ArrayList<>();
        for (int i = 0; i < slices.size(); i++) {
            PdfSliceArtifact slice = slices.get(i);
            int windowIndex = i + 1;
            boolean skipFirstPage = i > 0 && options.overlapPages() > 0;
            int pagesToTranscribe = pagesToTranscribe(slice, skipFirstPage);
            String userPrompt = PromptText.render(prompts.transcribeUser(),
                    Map.of("n", String.valueOf(pagesToTranscribe)));
            futures.add(CompletableFuture.supplyAsync(() -> {
                WindowCall call = limiter.run(() -> transcribeWindow(windowIndex, slice, skipFirstPage,
                        pagesToTranscribe, prompts.transcribeSystem(), userPrompt, modelId));
                progress.windowTranscribed();
                return call;
            }, executor));
        }
        List<WindowCall> windowCalls = join(futures);

        List<Window> windows = new ArrayList<>();
        List<LlmCallRecord> calls = new ArrayList<>();
        List<String> texts = new ArrayList<>();
        int skipped = 0;
        for (WindowCall windowCall : windowCalls) {
            calls.add(windowCall.call());
            if (windowCall.skippedPages()) {
                skipped++;
                log.warn("전사 창 쪽 누락 — 재전사 없이 창 결과 사용 [content={}, window={}, pages={}-{}, sent={}, returned={}]",
                        content.getId(), windowCall.windowIndex(), windowCall.slice().pageStart(),
                        windowCall.slice().pageEnd(), windowCall.pagesToTranscribe(), windowCall.entries());
            }
            String body = windowCall.body();
            Window window = new Window(windowCall.slice().pageStart(), windowCall.slice().pageEnd(), body.length(),
                    body.isBlank(), windowCall.durationMs(), windowCall.entries());
            windows.add(window);
            if (!window.blank()) {
                texts.add(body);
            }
        }
        if (texts.isEmpty()) {
            throw new TranscriptionEmptyException();
        }
        String text = String.join("\n\n", texts);
        long durationMs = (System.nanoTime() - start) / 1_000_000;
        log.info("단계 파이프라인 전사 완료 [content={}, windows={}, blank={}, skipped={}, chars={}, model={}]",
                content.getId(), windows.size(), windows.size() - texts.size(), skipped, text.length(), modelId);
        return new StagedTranscription(windows, text, text.length(), durationMs, calls);
    }

    private WindowCall transcribeWindow(int windowIndex, PdfSliceArtifact slice, boolean skipFirstPage,
                                        int pagesToTranscribe, String systemPrompt, String userPrompt,
                                        String modelId) {
        String url = sliceStore.urlOf(slice.s3Key());
        long start = System.nanoTime();
        TranscribedDocument document = llmClient.transcribeDocumentPages(modelId, url, systemPrompt, userPrompt,
                maxOutputTokens);
        long durationMs = (System.nanoTime() - start) / 1_000_000;
        String body = numbered(document.pages(), slice, skipFirstPage, pagesToTranscribe);
        LlmCallRecord call = new LlmCallRecord(KIND, windowIndex, modelId,
                TokenEstimator.estimateTokens(systemPrompt + userPrompt), TokenEstimator.estimateTokens(body),
                durationMs);
        return new WindowCall(windowIndex, slice, skipFirstPage, pagesToTranscribe, document.entries(), body,
                durationMs, call);
    }

    // 응답 위치 → 실제 쪽수. 겹침 창(skipFirstPage)은 겹친 첫 장을 빼고 n 장을 받으라고 지시하므로 위치 1 이 시작 페이지 + 1 이다.
    // 모델이 n 장보다 많이 적었으면(겹친 첫 장까지 적음) 보정하지 않는다. 창 끝 페이지를 넘는 위치는 끝 페이지로 둔다
    static String numbered(List<TranscribedPage> pages, PdfSliceArtifact slice, boolean skipFirstPage,
                           int pagesToTranscribe) {
        int maxPosition = pages.stream().mapToInt(TranscribedPage::position).max().orElse(0);
        int offset = skipFirstPage && maxPosition <= pagesToTranscribe ? 1 : 0;
        return pages.stream()
                .filter(page -> page.content() != null && !page.content().isBlank())
                .map(page -> FragmentSplitter.pageMarker(
                        Math.min(slice.pageEnd(), slice.pageStart() + offset + page.position() - 1))
                        + "\n" + page.content())
                .collect(Collectors.joining("\n\n"));
    }

    // 변환 창이 문서 한도(maxSliceBytes)를 넘으면 AI 호출 없이 즉시 실패 — PdfTranscriptionService.checkSliceSizes 와 같은 규칙
    private void checkSliceSizes(List<PdfSliceArtifact> slices) {
        for (PdfSliceArtifact slice : slices) {
            long bytes = slice.pdfByteSize() == null ? 0L : slice.pdfByteSize();
            if (bytes > maxSliceBytes) {
                throw new PdfProcessingException(
                        "변환 창이 문서 한도를 초과: pages=%d-%d, bytes=%d, limit=%d".formatted(
                                slice.pageStart(), slice.pageEnd(), bytes, maxSliceBytes));
            }
        }
    }

    // 창에서 실제로 받아 적을 페이지 수 — 겹침 창(두 번째부터)은 문맥용 첫 장을 뺀다
    private static int pagesToTranscribe(PdfSliceArtifact slice, boolean skipFirstPage) {
        return slice.pageEnd() - slice.pageStart() + 1 - (skipFirstPage ? 1 : 0);
    }

    private static <T> List<T> join(List<CompletableFuture<T>> futures) {
        try {
            return futures.stream().map(CompletableFuture::join).toList();
        } catch (CompletionException e) {
            if (e.getCause() instanceof RuntimeException cause) {
                throw cause;
            }
            throw e;
        }
    }

    // 창 호출 하나 — entries 는 응답 항목 수(모르면 -1), body 는 쪽수 구분자를 단 전사본.
    // skippedPages: 항목 수가 보낸 쪽수보다 적다 — 모델이 쪽을 건너뛰었거나 출력이 상한에 잘렸다. 다시 전사하지 않고(재전사는 잡을 1~2분
    // 늦췄다, 2026-11-02) 경고 로그로만 남긴다. 건너뛴 쪽 뒤의 쪽수는 창 안에서 당겨질 수 있지만 창 범위는 벗어나지 않는다(numbered)
    private record WindowCall(int windowIndex, PdfSliceArtifact slice, boolean skipFirstPage, int pagesToTranscribe,
                              int entries, String body, long durationMs, LlmCallRecord call) {

        boolean skippedPages() {
            return entries >= 0 && entries < pagesToTranscribe && pagesToTranscribe > 1;
        }
    }
}
