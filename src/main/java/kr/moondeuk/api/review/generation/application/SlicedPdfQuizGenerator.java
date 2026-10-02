package kr.moondeuk.api.review.generation.application;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.task.TaskExecutor;
import org.springframework.stereotype.Component;

import kr.moondeuk.api.content.domain.Content;
import kr.moondeuk.api.review.generation.application.dto.PdfSplitPreviewResult;
import kr.moondeuk.api.review.generation.infrastructure.ai.BedrockConcurrencyLimiter;
import kr.moondeuk.api.review.generation.infrastructure.ai.LlmClient;
import kr.moondeuk.api.review.generation.infrastructure.ai.QuizSourceDocument;
import kr.moondeuk.api.review.generation.infrastructure.ai.StackedSummaryPromptProvider;
import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.pdf.PdfSliceArtifact;
import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.pdf.PdfSliceParams;
import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.pdf.PdfSliceStore;
import kr.moondeuk.api.review.quiz.domain.QuizCommand;
import kr.moondeuk.api.review.quiz.exception.NoValidQuizException;
import lombok.extern.slf4j.Slf4j;

// 운영 PDF_SLICES 경로(DEV-422): pdf(·pptx 렌더 pdf) 를 페이지 슬라이스(≤4.5MB·≤N페이지)로 나눠 슬라이스마다 통째(WHOLE_FILE 과 같은 프롬프트) 호출,
// 문항 수는 ceil(예산/슬라이스 수)씩 지시하고 슬라이스 순으로 합쳐 예산에서 절단한다. 슬라이스가 하나면 WHOLE_FILE 과 동일.
// 슬라이스는 이미지 위주 PDF 라 텍스트 임베딩·클러스터링을 태울 수 없다 — 멀티모달 텍스트 변환은 후속 티켓.
@Slf4j
@Component
public class SlicedPdfQuizGenerator {

    private final PdfSlicingService slicingService;
    private final PdfSliceStore sliceStore;
    private final LlmClient llmClient;
    private final GenerationModels models;
    private final StackedSummaryPromptProvider promptProvider;
    private final TaskExecutor executor;
    private final BedrockConcurrencyLimiter limiter;
    private final int totalBudget;
    private final long maxSliceBytes;
    private final int maxPagesPerSlice;

    public SlicedPdfQuizGenerator(PdfSlicingService slicingService,
                                  PdfSliceStore sliceStore,
                                  LlmClient llmClient,
                                  StackedSummaryPromptProvider promptProvider,
                                  @Qualifier("virtualTaskExecutor") TaskExecutor executor,
                                  BedrockConcurrencyLimiter limiter,
                                  GenerationModels models,
                                  @Value("${app.review.generation.cluster.total-budget}") int totalBudget,
                                  @Value("${app.review.split.pdf-max-slice-bytes}") long maxSliceBytes,
                                  @Value("${app.review.generation.pdf.max-pages-per-slice}") int maxPagesPerSlice) {
        // 잘못된 설정으로 조용히 예산 0·슬라이스 0 이 되지 않게 기동 시점에 실패시킨다.
        // 페이지 상한 1000 은 한 슬라이스가 컨텍스트를 압도하지 않게 하는 안전값(기본 40)
        if (totalBudget < 1 || maxSliceBytes < 1 || maxPagesPerSlice < 1 || maxPagesPerSlice > 1000) {
            throw new IllegalArgumentException("PDF 슬라이스 설정이 잘못됨: budget=" + totalBudget
                    + ", maxSliceBytes=" + maxSliceBytes + ", maxPagesPerSlice=" + maxPagesPerSlice);
        }
        this.slicingService = slicingService;
        this.sliceStore = sliceStore;
        this.llmClient = llmClient;
        this.models = models;
        this.promptProvider = promptProvider;
        this.executor = executor;
        this.limiter = limiter;
        this.totalBudget = totalBudget;
        this.maxSliceBytes = maxSliceBytes;
        this.maxPagesPerSlice = maxPagesPerSlice;
    }

    public List<QuizCommand> generate(Content content) {
        PdfSplitPreviewResult sliced = slicingService.slice(content.getMemberId(), content,
                PdfSliceParams.byteBudget(maxSliceBytes, maxPagesPerSlice));
        List<PdfSliceArtifact> slices = sliced.slices();
        if (slices.size() <= 1) {
            // 분할이 무의미하면 WHOLE_FILE 과 같은 통째 호출 — 슬라이스 파생물은 TTL 로 정리된다
            return llmClient.generateQuizCommands(models.generation(), QuizSourceDocument.withoutImages(content.getUrl()), "");
        }
        int perSlice = (int) Math.ceil(totalBudget / (double) slices.size());
        String instruction = promptProvider.countInstruction(perSlice);
        List<CompletableFuture<List<QuizCommand>>> futures = new ArrayList<>();
        for (int i = 0; i < slices.size(); i++) {
            int index = i + 1;
            String url = sliceStore.urlOf(slices.get(i).s3Key());
            futures.add(CompletableFuture.supplyAsync(
                    () -> limiter.run(() -> generateSlice(index, url, instruction, perSlice)),
                    executor));
        }
        List<QuizCommand> merged = new ArrayList<>();
        try {
            futures.forEach(future -> merged.addAll(future.join()));
        } catch (CompletionException e) {
            if (e.getCause() instanceof RuntimeException cause) {
                throw cause;
            }
            throw e;
        }
        log.info("PDF 슬라이스 생성 완료 [content={}, slices={}, perSlice={}, quizzes={}]", content.getId(),
                slices.size(), perSlice, merged.size());
        if (merged.isEmpty()) {
            throw new NoValidQuizException();
        }
        return merged.size() > totalBudget ? List.copyOf(merged.subList(0, totalBudget)) : List.copyOf(merged);
    }

    // 슬라이스 하나의 통째 호출. 표지·목차처럼 유효 문항이 0개인 슬라이스가 있어도 파일 전체를 실패시키지 않는다 —
    // 빈 목록으로 두고 전부 비었을 때만 호출자가 NoValidQuizException 을 던진다 (DEV-422).
    // 계약(perSlice) 초과분은 절단한다 — 앞 슬라이스가 예산을 독식해 뒤 슬라이스가 버려지는 것을 막는다.
    private List<QuizCommand> generateSlice(int index, String url, String instruction, int perSlice) {
        List<QuizCommand> quizzes;
        try {
            quizzes = llmClient.generateQuizCommands(models.generation(), QuizSourceDocument.withoutImages(url), instruction);
        } catch (NoValidQuizException e) {
            log.warn("슬라이스 유효 문항 없음 [slice={}]", index);
            return List.of();
        }
        if (quizzes.size() > perSlice) {
            log.warn("슬라이스 문항 계약 초과 생성 절단 [slice={}, 계약={}, 생성={}]", index, perSlice, quizzes.size());
            return List.copyOf(quizzes.subList(0, perSlice));
        }
        return quizzes;
    }
}
