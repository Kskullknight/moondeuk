package kr.moondeuk.api.review.workbench.application.staged;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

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
import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.pdf.PdfSliceArtifact;
import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.pdf.PdfSliceParams;
import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.pdf.PdfSliceStore;
import kr.moondeuk.api.review.workbench.domain.staged.StagedRun.Transcription;
import kr.moondeuk.api.review.workbench.domain.staged.StagedRun.Window;
import lombok.extern.slf4j.Slf4j;

// 단계 파이프라인 전사 — PDF 를 요청 창 크기·겹침으로 슬라이싱해 창마다 요청 프롬프트(시스템·사용자)로 병렬 전사하고, 비지 않은
// 창 텍스트를 빈 줄로 이어 전사본 1개를 만든다. 운영 PdfTranscriptionService 와 달리 캐시 조회·저장이 없다(프롬프트·창·모델을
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

    public Transcription run(Content content, StagedOptions options, StagedPrompts prompts, String modelId) {
        long start = System.nanoTime();
        List<PdfSliceArtifact> slices = slicingService.slice(content.getMemberId(), content,
                PdfSliceParams.fixedPages(options.pagesPerWindow(), options.overlapPages())).slices();
        checkSliceSizes(slices);

        List<CompletableFuture<WindowResult>> futures = new ArrayList<>();
        for (int i = 0; i < slices.size(); i++) {
            PdfSliceArtifact slice = slices.get(i);
            int windowIndex = i + 1;
            boolean skipFirstPage = i > 0 && options.overlapPages() > 0;
            String userPrompt = PromptText.render(prompts.transcribeUser(),
                    Map.of("n", String.valueOf(pagesToTranscribe(slice, skipFirstPage))));
            futures.add(CompletableFuture.supplyAsync(
                    () -> limiter.run(() -> transcribeOne(windowIndex, slice, prompts.transcribeSystem(), userPrompt,
                            modelId)),
                    executor));
        }
        List<WindowResult> results = join(futures);

        List<Window> windows = new ArrayList<>();
        List<LlmCallRecord> calls = new ArrayList<>();
        List<String> texts = new ArrayList<>();
        for (WindowResult result : results) {
            windows.add(result.window());
            calls.add(result.call());
            if (!result.window().blank()) {
                texts.add(result.text());
            }
        }
        if (texts.isEmpty()) {
            throw new TranscriptionEmptyException();
        }
        String text = String.join("\n\n", texts);
        long durationMs = (System.nanoTime() - start) / 1_000_000;
        log.info("단계 파이프라인 전사 완료 [content={}, windows={}, blank={}, chars={}, model={}]", content.getId(),
                windows.size(), windows.size() - texts.size(), text.length(), modelId);
        return new Transcription(windows, text, text.length(), durationMs, calls);
    }

    private WindowResult transcribeOne(int windowIndex, PdfSliceArtifact slice, String systemPrompt, String userPrompt,
                                       String modelId) {
        String url = sliceStore.urlOf(slice.s3Key());
        long start = System.nanoTime();
        String text = llmClient.transcribeDocument(modelId, url, systemPrompt, userPrompt, maxOutputTokens);
        long durationMs = (System.nanoTime() - start) / 1_000_000;
        boolean blank = text == null || text.isBlank();
        String body = blank ? "" : text;
        Window window = new Window(slice.pageStart(), slice.pageEnd(), body.length(), blank, durationMs);
        LlmCallRecord call = new LlmCallRecord(KIND, windowIndex, modelId,
                TokenEstimator.estimateTokens(systemPrompt + userPrompt), TokenEstimator.estimateTokens(body),
                durationMs);
        return new WindowResult(window, body, call);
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

    private record WindowResult(Window window, String text, LlmCallRecord call) {
    }
}
