package kr.moondeuk.api.review.generation.application.staged;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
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

    // 진행률(DEV-655) — 창을 자르면 창 수를, 창 전사가 끝날 때마다 완료를 알린다. 쪽별 재전사는 개수를 몰라 알리지 않는다
    public StagedTranscription run(Content content, StagedOptions options, StagedPrompts prompts, String modelId,
                                   StagedProgress progress) {
        long start = System.nanoTime();
        // 창 자르기와 쪽별 재전사가 같은 준비 PDF 를 쓴다 — docx 렌더·다운로드·회전 판정은 한 번
        try (PdfSlicingService.PreparedPdf prepared = slicingService.prepare(content)) {
            return run(content, prepared, options, prompts, modelId, start, progress);
        }
    }

    private StagedTranscription run(Content content, PdfSlicingService.PreparedPdf prepared, StagedOptions options,
                                    StagedPrompts prompts, String modelId, long start, StagedProgress progress) {
        List<PdfSliceArtifact> slices = slicingService.slice(content.getMemberId(), content, prepared,
                PdfSliceParams.fixedPages(options.pagesPerWindow(), options.overlapPages())).slices();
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
        Map<Integer, List<PageCall>> repaired = repairSkippedPages(content, prepared, windowCalls, prompts, modelId);

        List<Window> windows = new ArrayList<>();
        List<LlmCallRecord> calls = new ArrayList<>();
        List<String> texts = new ArrayList<>();
        for (WindowCall windowCall : windowCalls) {
            calls.add(windowCall.call());
            List<PageCall> pageCalls = repaired.get(windowCall.windowIndex());
            String body;
            Window window;
            if (pageCalls == null) {
                body = windowCall.body();
                window = new Window(windowCall.slice().pageStart(), windowCall.slice().pageEnd(), body.length(),
                        body.isBlank(), windowCall.durationMs(), windowCall.entries(), false);
            } else {
                body = pageCalls.stream().map(PageCall::body).filter(b -> !b.isBlank())
                        .collect(Collectors.joining("\n\n"));
                long durationMs = windowCall.durationMs() + pageCalls.stream().mapToLong(PageCall::durationMs).sum();
                window = new Window(windowCall.slice().pageStart(), windowCall.slice().pageEnd(), body.length(),
                        body.isBlank(), durationMs, windowCall.entries(), true);
                pageCalls.forEach(pageCall -> calls.add(pageCall.call()));
            }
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
        log.info("단계 파이프라인 전사 완료 [content={}, windows={}, blank={}, perPage={}, chars={}, model={}]",
                content.getId(), windows.size(), windows.size() - texts.size(), repaired.size(), text.length(),
                modelId);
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

    // 응답 항목 수가 보낸 쪽수보다 적은 창 — 모델이 페이지를 통째로 건너뛰면 그 뒤 쪽수가 당겨지고, 모델이 적은 page 번호도 건너뛴 채
    // 이어 붙여 믿을 수 없다(10/16 run 5ef1cb6e: 목차 2쪽을 빼고 3·4쪽을 2·3쪽으로 적음). 그런 창만 한 쪽짜리 슬라이스로 쪽마다 다시
    // 전사한다 — 한 쪽씩이면 쪽수가 틀릴 수 없다. 창 번호 → 쪽별 결과(쪽 순), 다시 전사할 창이 없으면 빈 맵(슬라이싱도 하지 않음)
    private Map<Integer, List<PageCall>> repairSkippedPages(Content content, PdfSlicingService.PreparedPdf prepared,
                                                            List<WindowCall> windowCalls, StagedPrompts prompts,
                                                            String modelId) {
        List<WindowCall> skipped = windowCalls.stream().filter(WindowCall::skippedPages).toList();
        if (skipped.isEmpty()) {
            return Map.of();
        }
        Map<Integer, PdfSliceArtifact> singlePages = new HashMap<>();
        for (PdfSliceArtifact slice : slicingService.slice(content.getMemberId(), content, prepared,
                PdfSliceParams.fixedPages(1, 0)).slices()) {
            singlePages.put(slice.pageStart(), slice);
        }
        String userPrompt = PromptText.render(prompts.transcribeUser(), Map.of("n", "1"));
        Map<Integer, List<CompletableFuture<PageCall>>> futures = new LinkedHashMap<>();
        for (WindowCall windowCall : skipped) {
            int first = windowCall.slice().pageStart() + (windowCall.skipFirstPage() ? 1 : 0);
            List<CompletableFuture<PageCall>> pageFutures = new ArrayList<>();
            for (int page = first; page <= windowCall.slice().pageEnd(); page++) {
                PdfSliceArtifact single = singlePages.get(page);
                if (single == null) {
                    throw new PdfProcessingException("쪽별 재전사 슬라이스 없음: page=" + page);
                }
                checkSliceSizes(List.of(single));
                int pageNumber = page;
                pageFutures.add(CompletableFuture.supplyAsync(() -> limiter.run(() -> transcribePage(
                        windowCall.windowIndex(), pageNumber, single, prompts.transcribeSystem(), userPrompt,
                        modelId)), executor));
            }
            futures.put(windowCall.windowIndex(), pageFutures);
            log.info("전사 창 쪽 누락 — 쪽별 재전사 [window={}, pages={}-{}, sent={}, returned={}]",
                    windowCall.windowIndex(), windowCall.slice().pageStart(), windowCall.slice().pageEnd(),
                    windowCall.pagesToTranscribe(), windowCall.entries());
        }
        Map<Integer, List<PageCall>> result = new LinkedHashMap<>();
        futures.forEach((window, pageFutures) -> result.put(window, join(pageFutures)));
        return result;
    }

    // 한 쪽짜리 슬라이스 전사 — 응답 위치·page 와 무관하게 그 쪽 번호를 단다
    private PageCall transcribePage(int windowIndex, int page, PdfSliceArtifact single, String systemPrompt,
                                    String userPrompt, String modelId) {
        String url = sliceStore.urlOf(single.s3Key());
        long start = System.nanoTime();
        TranscribedDocument document = llmClient.transcribeDocumentPages(modelId, url, systemPrompt, userPrompt,
                maxOutputTokens);
        long durationMs = (System.nanoTime() - start) / 1_000_000;
        String body = document.pages().stream()
                .map(TranscribedPage::content)
                .filter(content -> content != null && !content.isBlank())
                .collect(Collectors.joining("\n\n"));
        String marked = body.isBlank() ? "" : FragmentSplitter.pageMarker(page) + "\n" + body;
        LlmCallRecord call = new LlmCallRecord(KIND, windowIndex, modelId,
                TokenEstimator.estimateTokens(systemPrompt + userPrompt), TokenEstimator.estimateTokens(marked),
                durationMs);
        return new PageCall(marked, durationMs, call);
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

    // 창 호출 하나 — entries 는 응답 항목 수(모르면 -1), body 는 쪽수 구분자를 단 전사본
    private record WindowCall(int windowIndex, PdfSliceArtifact slice, boolean skipFirstPage, int pagesToTranscribe,
                              int entries, String body, long durationMs, LlmCallRecord call) {

        boolean skippedPages() {
            return entries >= 0 && entries < pagesToTranscribe && pagesToTranscribe > 1;
        }
    }

    private record PageCall(String body, long durationMs, LlmCallRecord call) {
    }
}
