package kr.moondeuk.api.review.generation.application;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.task.TaskExecutor;
import org.springframework.stereotype.Component;

import kr.moondeuk.api.content.domain.Content;
import kr.moondeuk.api.review.generation.application.dto.PdfSplitPreviewResult;
import kr.moondeuk.api.review.generation.exception.PdfProcessingException;
import kr.moondeuk.api.review.generation.exception.TranscriptionEmptyException;
import kr.moondeuk.api.review.generation.infrastructure.ai.LlmConcurrencyLimiter;
import kr.moondeuk.api.review.generation.infrastructure.ai.LlmClient;
import kr.moondeuk.api.review.generation.infrastructure.ai.PdfTranscribePromptProvider;
import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.chunk.Chunk;
import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.pdf.PdfSliceArtifact;
import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.pdf.PdfSliceParams;
import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.pdf.PdfSliceStore;
import kr.moondeuk.api.review.generation.infrastructure.ai.transcribe.PdfTranscript;
import kr.moondeuk.api.review.generation.infrastructure.ai.transcribe.PdfTranscriptStore;
import lombok.extern.slf4j.Slf4j;

// PDF 전사(DEV-422) — 이미지 위주 PDF 를 페이지 창으로 잘라 저렴한 멀티모달 모델에 원본 그대로 보내 텍스트로 받아 적고,
// 그 텍스트를 Chunk 로 만들어 md 와 같은 클러스터 경로를 태운다. 프로필(창 크기·겹침·모델·파일 크기)이 같으면
// S3 캐시를 재사용해 재생성 때 재변환을 피한다(재업로드로 파일 크기가 바뀌면 캐시 무효화).
@Slf4j
@Component
public class PdfTranscriptionService {

    private final PdfSlicingService slicingService;
    private final PdfSliceStore sliceStore;
    private final PdfTranscriptStore transcriptStore;
    private final LlmClient llmClient;
    private final PdfTranscribePromptProvider promptProvider;
    private final TaskExecutor executor;
    private final LlmConcurrencyLimiter limiter;
    private final int pagesPerChunk;
    private final int overlapPages;
    private final String modelId;
    private final int maxOutputTokens;
    private final boolean cacheEnabled;
    private final long maxSliceBytes;

    public PdfTranscriptionService(PdfSlicingService slicingService,
                                   PdfSliceStore sliceStore,
                                   PdfTranscriptStore transcriptStore,
                                   LlmClient llmClient,
                                   PdfTranscribePromptProvider promptProvider,
                                   @Qualifier("virtualTaskExecutor") TaskExecutor executor,
                                   LlmConcurrencyLimiter limiter,
                                   @Value("${app.review.generation.pdf.transcribe.pages-per-chunk}")
                                   int pagesPerChunk,
                                   @Value("${app.review.generation.pdf.transcribe.overlap-pages}") int overlapPages,
                                   @Value("${app.review.generation.pdf.transcribe.model-id}") String modelId,
                                   @Value("${app.review.generation.pdf.transcribe.max-output-tokens}")
                                   int maxOutputTokens,
                                   @Value("${app.review.generation.pdf.transcribe.cache-enabled}")
                                   boolean cacheEnabled,
                                   @Value("${app.review.split.pdf-max-slice-bytes}") long maxSliceBytes) {
        // 프롬프트가 겹친 첫 페이지 1장만 문맥 제외를 지시하므로(I4) overlap-pages 가 2 이상이면 중복 변환이 생긴다.
        if (overlapPages < 0 || overlapPages > 1) {
            throw new IllegalArgumentException(
                    "프롬프트가 첫 페이지 1장만 제외하므로 overlap-pages 는 0 또는 1이어야 합니다: " + overlapPages);
        }
        // 잘못된 설정으로 조용히 창이 0장이거나 겹침이 창을 넘어서지 않게 기동 시점에 실패시킨다.
        if (pagesPerChunk < 1 || overlapPages >= pagesPerChunk || maxOutputTokens < 1
                || modelId == null || modelId.isBlank() || maxSliceBytes < 1) {
            throw new IllegalArgumentException("PDF 전사 설정이 잘못됨: pagesPerChunk=" + pagesPerChunk
                    + ", overlapPages=" + overlapPages + ", maxOutputTokens=" + maxOutputTokens
                    + ", modelId=" + modelId + ", maxSliceBytes=" + maxSliceBytes);
        }
        this.slicingService = slicingService;
        this.sliceStore = sliceStore;
        this.transcriptStore = transcriptStore;
        this.llmClient = llmClient;
        this.promptProvider = promptProvider;
        this.executor = executor;
        this.limiter = limiter;
        this.pagesPerChunk = pagesPerChunk;
        this.overlapPages = overlapPages;
        this.modelId = modelId;
        this.maxOutputTokens = maxOutputTokens;
        this.cacheEnabled = cacheEnabled;
        this.maxSliceBytes = maxSliceBytes;
    }

    public List<Chunk> transcribe(Content content) {
        return transcribe(content, null);
    }

    // 워크벤치가 실행 단위로 모델을 바꿔 비교할 때 쓴다 — null·공백이면 설정 모델. 모델이 프로필(캐시 키)에 들어가 결과가 섞이지 않는다
    public List<Chunk> transcribe(Content content, String modelIdOverride) {
        String model = modelIdOverride == null || modelIdOverride.isBlank() ? modelId : modelIdOverride.strip();
        String profile = profileOf(content, model);
        boolean cached = false;
        List<PdfTranscript.Page> pages;
        if (cacheEnabled) {
            Optional<PdfTranscript> loaded = loadCached(content, profile);
            if (loaded.isPresent()) {
                pages = loaded.get().pages();
                cached = true;
            } else {
                pages = generatePages(content, profile, model);
            }
        } else {
            pages = generatePages(content, profile, model);
        }

        List<Chunk> chunks = pages.stream().map(page -> Chunk.of(page.text())).toList();
        if (chunks.isEmpty()) {
            // 빈 창은 generatePages 가 걸러내므로 모든 창의 전사가 빈 경우다 — 원본이 빈 경우(EMPTY_CONTENT)와 구분 (DEV-598)
            throw new TranscriptionEmptyException();
        }
        long chars = pages.stream().mapToLong(page -> page.text().length()).sum();
        logCompletion(content, cached, pages.size(), chunks.size(), chars);
        return chunks;
    }

    public String defaultModelId() {
        return modelId;
    }

    // 캐시 조회는 best-effort(I2) — 역직렬화·네트워크 실패는 캐시 미스로 취급하고 전사를 진행한다
    private Optional<PdfTranscript> loadCached(Content content, String profile) {
        try {
            return transcriptStore.load(content.getMemberId(), content.getId(), profile);
        } catch (RuntimeException e) {
            log.warn("PDF 전사 캐시 조회 실패, 미스로 처리 [content={}, profile={}]", content.getId(), profile, e);
            return Optional.empty();
        }
    }

    // 슬라이스 후 팬아웃 전 바이트 상한을 검사하고(I1), 전사 후 빈 창을 관측 로그로 남긴다(I5)
    private List<PdfTranscript.Page> generatePages(Content content, String profile, String model) {
        PdfSplitPreviewResult sliced = slicingService.slice(content.getMemberId(), content,
                PdfSliceParams.fixedPages(pagesPerChunk, overlapPages, maxSliceBytes));
        List<PdfSliceArtifact> slices = sliced.slices();
        checkSliceSizes(slices);
        List<String> texts = transcribeSlices(slices, model);

        List<PdfTranscript.Page> pages = new ArrayList<>();
        List<String> blankWindowRanges = new ArrayList<>();
        for (int i = 0; i < slices.size(); i++) {
            String text = texts.get(i);
            PdfSliceArtifact slice = slices.get(i);
            if (text == null || text.isBlank()) {
                blankWindowRanges.add("%d-%d".formatted(slice.pageStart(), slice.pageEnd()));
                continue;
            }
            pages.add(new PdfTranscript.Page(slice.pageStart(), slice.pageEnd(), text));
        }
        if (!blankWindowRanges.isEmpty()) {
            log.warn("전사 결과 빈 창 [content={}, blankWindows={}, pages={}]", content.getId(),
                    blankWindowRanges.size(), blankWindowRanges);
        }

        if (cacheEnabled && !pages.isEmpty()) {
            try {
                transcriptStore.save(content.getMemberId(), content.getId(), profile,
                        new PdfTranscript(model, pagesPerChunk, overlapPages, pages));
            } catch (RuntimeException e) {
                log.warn("PDF 전사 캐시 저장 실패, 무시하고 계속 [content={}, profile={}]", content.getId(), profile, e);
            }
        }
        return pages;
    }

    // 변환 창이 Bedrock 문서 한도(maxSliceBytes)를 넘으면 AI 호출 없이 즉시 실패시킨다(I1) — 스캔 PDF 대응.
    // fixedPages 모드는 관대 정책(PagePdfSlicer)이라 초과 창도 에러 없이 만들어지므로 팬아웃 전에 여기서 걸러야 한다.
    private void checkSliceSizes(List<PdfSliceArtifact> slices) {
        for (PdfSliceArtifact slice : slices) {
            long bytes = slice.pdfByteSize() == null ? 0L : slice.pdfByteSize();
            if (bytes > maxSliceBytes) {
                log.warn("변환 창이 문서 한도를 초과 [pages={}-{}, bytes={}, limit={}]", slice.pageStart(),
                        slice.pageEnd(), bytes, maxSliceBytes);
                throw new PdfProcessingException(
                        "변환 창이 문서 한도를 초과: pages=%d-%d, bytes=%d, limit=%d".formatted(
                                slice.pageStart(), slice.pageEnd(), bytes, maxSliceBytes));
            }
        }
    }

    // 캐시 히트·미스 완료 로그를 한 곳으로 합친다(I5) — 히트는 cachedPages=, 미스는 slices= 로 창 수를 남긴다
    private void logCompletion(Content content, boolean cached, int pageCount, int chunkCount, long chars) {
        String pagesLabel = cached ? "cachedPages" : "slices";
        log.info("PDF 전사 완료 [content={}, " + pagesLabel + "={}, chunks={}, chars={}, cached={}]",
                content.getId(), pageCount, chunkCount, chars, cached);
    }

    // 창에서 실제로 받아 적을 페이지 수(DEV-597) — 첨부 페이지 수에서 겹침 창의 문맥용 첫 장을 뺀다.
    // 슬라이서가 이전 창에 완전히 포함되는 창은 만들지 않으므로 겹침 창도 새 페이지가 최소 1장이다
    private static int pagesToTranscribe(PdfSliceArtifact slice, boolean skipFirstPage) {
        return slice.pageEnd() - slice.pageStart() + 1 - (skipFirstPage ? 1 : 0);
    }

    // 프로필(DEV-422) — 출력 형식 버전(v2: 페이지별 구조화 출력, DEV-597)·창 크기·겹침·모델·파일 크기가 모두 같아야 캐시를 재사용한다(재업로드는 파일 크기 변경으로 무효화).
    private String profileOf(Content content, String model) {
        String sanitizedModelId = model.replaceAll("[^A-Za-z0-9.-]", "_");
        return "v2-p%d-o%d-%s-%d".formatted(pagesPerChunk, overlapPages, sanitizedModelId, content.getFileSize());
    }

    // 슬라이스마다 병렬 전사 — 두 번째 창부터는 겹친 첫 페이지를 문맥으로만 쓰고 전사에서 제외하도록 지시한다.
    private List<String> transcribeSlices(List<PdfSliceArtifact> slices, String model) {
        List<CompletableFuture<String>> futures = new ArrayList<>();
        for (int i = 0; i < slices.size(); i++) {
            PdfSliceArtifact slice = slices.get(i);
            String url = sliceStore.urlOf(slice.s3Key());
            boolean skipFirstPage = i > 0 && overlapPages > 0;
            String userPrompt = promptProvider.userPrompt(skipFirstPage, pagesToTranscribe(slice, skipFirstPage));
            futures.add(CompletableFuture.supplyAsync(
                    () -> limiter.run(() -> llmClient.transcribeDocument(model, url, promptProvider.systemPrompt(),
                            userPrompt, maxOutputTokens)),
                    executor));
        }
        try {
            return futures.stream().map(CompletableFuture::join).toList();
        } catch (CompletionException e) {
            if (e.getCause() instanceof RuntimeException cause) {
                throw cause;
            }
            throw e;
        }
    }
}
